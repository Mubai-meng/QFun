#include "runtime_assets.h"

#include <android/log.h>
#include <dirent.h>
#include <fcntl.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <string>
#include <string_view>

#include <miniz.h>

#define TAG "QFunRuntime"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

namespace qfun {
namespace {

const char* CurrentAbi() {
#if defined(__aarch64__)
    return "arm64-v8a";
#elif defined(__arm__)
    return "armeabi-v7a";
#elif defined(__x86_64__)
    return "x86_64";
#elif defined(__i386__)
    return "x86";
#else
    return nullptr;
#endif
}

struct ModuleFdGuard {
    int& fd;
    ~ModuleFdGuard() {
        if (fd >= 0) close(fd);
        fd = -1;
    }
};

struct LockGuard {
    int fd = -1;
    bool locked = false;
    explicit LockGuard(const std::string& path) {
        fd = open(path.c_str(), O_CREAT | O_RDWR | O_CLOEXEC | O_NOFOLLOW, 0600);
        if (fd < 0) return;
        int result;
        do {
            result = flock(fd, LOCK_EX);
        } while (result < 0 && errno == EINTR);
        locked = result == 0;
    }
    ~LockGuard() {
        if (fd >= 0) {
            if (locked) flock(fd, LOCK_UN);
            close(fd);
        }
    }
};

std::string ParseUuid(mz_zip_archive* zip) {
    size_t size = 0;
    char* data = reinterpret_cast<char*>(mz_zip_reader_extract_file_to_heap(zip, "module.prop", &size, 0));
    if (!data) return "";

    std::string_view content(data, size);
    std::string uuid;
    size_t pos = content.find("uuid=");
    if (pos != std::string_view::npos) {
        pos += 5;
        size_t end = content.find_first_of("\r\n", pos);
        uuid = std::string(content.substr(pos, end == std::string_view::npos ? end : end - pos));
    }
    mz_free(data);
    return uuid;
}

// miniz reads from explicit offsets, so sibling processes cannot disturb a
// shared inherited descriptor's seek position while inspecting module.prop.
size_t ReadZipAt(void* opaque, mz_uint64 offset, void* buffer, size_t size) {
    const int fd = *static_cast<int*>(opaque);
    size_t total = 0;
    while (total < size) {
        const ssize_t count = pread(fd, static_cast<char*>(buffer) + total,
            size - total, static_cast<off_t>(offset + total));
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) break;
        total += static_cast<size_t>(count);
    }
    return total;
}

std::string ReadFdUuid(int fd) {
    struct stat st{};
    if (fd < 0 || fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0) return "";
    mz_zip_archive zip{};
    zip.m_pRead = ReadZipAt;
    zip.m_pIO_opaque = &fd;
    std::string uuid;
    if (mz_zip_reader_init(&zip, static_cast<mz_uint64>(st.st_size), 0)) {
        uuid = ParseUuid(&zip);
        mz_zip_reader_end(&zip);
    }
    return uuid;
}

bool ReadAt(int fd, char* data, size_t size, off_t offset) {
    size_t total = 0;
    while (total < size) {
        const ssize_t count = pread(fd, data + total, size - total, offset + static_cast<off_t>(total));
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return false;
        total += static_cast<size_t>(count);
    }
    return true;
}

// UUID and versionCode may be identical across APKs, so a redeployment is verified byte by
// byte. The reuse path relies on the marker's source identity (uuid + size + mtime) instead,
// which keeps startup from re-reading the whole module APK in every process.
// pread preserves the source descriptor's offset for the later deployment copy.
bool SameApkContent(int source, const std::string& path) {
    const int target = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (target < 0) return false;

    struct stat src{}, dst{};
    bool equal = fstat(source, &src) == 0 && fstat(target, &dst) == 0 &&
        S_ISREG(src.st_mode) && S_ISREG(dst.st_mode) && src.st_size > 0 &&
        src.st_size == dst.st_size;
    char source_buffer[32768], target_buffer[32768];
    for (off_t offset = 0; equal && offset < src.st_size;) {
        const auto size = static_cast<size_t>(std::min<off_t>(sizeof(source_buffer), src.st_size - offset));
        equal = ReadAt(source, source_buffer, size, offset) &&
            ReadAt(target, target_buffer, size, offset) &&
            memcmp(source_buffer, target_buffer, size) == 0;
        offset += static_cast<off_t>(size);
    }
    close(target);
    return equal;
}

bool RemoveTree(const std::string& path) {
    struct stat st{};
    if (lstat(path.c_str(), &st) != 0) return errno == ENOENT;
    if (!S_ISDIR(st.st_mode)) return unlink(path.c_str()) == 0;

    DIR* dir = opendir(path.c_str());
    if (!dir) return false;
    bool success = true;
    while (dirent* item = readdir(dir)) {
        if (strcmp(item->d_name, ".") == 0 || strcmp(item->d_name, "..") == 0) continue;
        if (!RemoveTree(path + "/" + item->d_name)) success = false;
    }
    closedir(dir);
    return success && rmdir(path.c_str()) == 0;
}

bool WriteAll(int fd, const char* data, size_t size) {
    size_t offset = 0;
    while (offset < size) {
        const ssize_t count = write(fd, data + offset, size - offset);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return false;
        offset += static_cast<size_t>(count);
    }
    return true;
}

bool CopyModuleApk(int source, const std::string& path) {
    if (source < 0) return false;
    const int output = open(path.c_str(), O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0500);
    if (output < 0) return false;

    bool success = true;
    char buffer[32768];
    off_t offset = 0;
    while (success) {
        const ssize_t count = pread(source, buffer, sizeof(buffer), offset);
        if (count < 0 && errno == EINTR) continue;
        if (count == 0) break;
        if (count < 0) {
            success = false;
            break;
        }
        success = WriteAll(output, buffer, static_cast<size_t>(count));
        offset += static_cast<off_t>(count);
    }
    if (success) success = fsync(output) == 0;
    if (close(output) != 0) success = false;
    if (success) success = chmod(path.c_str(), 0500) == 0;
    if (!success) unlink(path.c_str());
    return success;
}

// Validate the files too: a completion marker alone cannot prove libraries still exist.
bool PrepareNativeLibraries(const std::string& apk_path, const std::string& library_path, bool extract) {
    const char* abi = CurrentAbi();
    if (apk_path.empty() || library_path.empty() || !abi) return false;
    mz_zip_archive zip{};
    if (!mz_zip_reader_init_file(&zip, apk_path.c_str(), 0)) return false;

    const std::string prefix = std::string("lib/") + abi + "/";
    const mz_uint count = mz_zip_reader_get_num_files(&zip);
    bool success = true;
    size_t libraries = 0;
    for (mz_uint i = 0; i < count && success; ++i) {
        mz_zip_archive_file_stat entry{};
        if (!mz_zip_reader_file_stat(&zip, i, &entry)) {
            success = false;
            break;
        }
        const std::string_view name(entry.m_filename);
        if (entry.m_is_directory || !name.starts_with(prefix) || !name.ends_with(".so")) continue;
        const std::string_view base = name.substr(prefix.size());
        if (base == "libqfun_zygisk.so" || base.find('/') != std::string_view::npos) continue;
        ++libraries;
        const std::string target = library_path + "/" + std::string(base);
        if (extract) {
            success = mz_zip_reader_extract_to_file(&zip, i, target.c_str(), 0) &&
                chmod(target.c_str(), 0500) == 0;
        }
        struct stat st{};
        success = success && lstat(target.c_str(), &st) == 0 && S_ISREG(st.st_mode) &&
            st.st_size > 0 && static_cast<mz_uint64>(st.st_size) == entry.m_uncomp_size;
    }
    mz_zip_reader_end(&zip);
    return success && libraries > 0;
}

bool ReadyMarkerMatches(const std::string& path, const std::string& marker) {
    const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    struct stat st{};
    std::string actual(marker.size(), '\0');
    const bool matches = fstat(fd, &st) == 0 && S_ISREG(st.st_mode) &&
        st.st_size == static_cast<off_t>(marker.size()) && ReadAt(fd, actual.data(), actual.size(), 0) &&
        actual == marker;
    close(fd);
    return matches;
}

bool WriteReadyMarker(const std::string& path, const std::string& marker) {
    const int fd = open(path.c_str(), O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0400);
    if (fd < 0) return false;
    bool success = WriteAll(fd, marker.data(), marker.size()) && fsync(fd) == 0;
    if (close(fd) != 0) success = false;
    if (!success) unlink(path.c_str());
    return success;
}

} // namespace

bool DeployRuntimeAssets([[maybe_unused]] JNIEnv* env, int& module_apk_fd, const char* data_dir, RuntimeAssets& assets) {
    ModuleFdGuard source{module_apk_fd};
    const char* abi = CurrentAbi();
    if (module_apk_fd < 0 || !data_dir || !*data_dir || !abi) return false;

    const std::string runtime_dir = std::string(data_dir) + "/qfun";
    assets.apk_path = runtime_dir + "/module.apk";
    assets.library_path = runtime_dir + "/lib";
    const std::string ready_path = runtime_dir + "/.runtime-ready";
    const std::string src_uuid = ReadFdUuid(module_apk_fd);
    if (src_uuid.empty()) {
        LOGE("runtime-cache-v3: source APK has no readable module UUID");
        return false;
    }
    // size + mtime change on every reinstall, so a marker hit proves the deployed copy came
    // from this exact file: it was already compared byte by byte when it was deployed.
    struct stat source_stat{};
    if (fstat(module_apk_fd, &source_stat) != 0 || !S_ISREG(source_stat.st_mode) ||
        source_stat.st_size <= 0) {
        LOGE("runtime-cache-v3: source APK stat failed: %s", strerror(errno));
        return false;
    }
    const std::string marker = "runtime-cache-v3\nabi=" + std::string(abi) + "\nuuid=" + src_uuid +
        "\nsize=" + std::to_string(static_cast<long long>(source_stat.st_size)) +
        "\nmtime=" + std::to_string(static_cast<long long>(source_stat.st_mtime)) + "\n";

    // Readers take the same lock as writers; never load an APK during a partial extraction.
    LockGuard lock(std::string(data_dir) + "/qfun.lock");
    if (!lock.locked) {
        LOGE("runtime-cache-v3: deployment lock failed: %s", strerror(errno));
        return false;
    }
    struct stat deployed{};
    const bool deployed_matches = stat(assets.apk_path.c_str(), &deployed) == 0 &&
        S_ISREG(deployed.st_mode) && deployed.st_size == source_stat.st_size;
    if (ReadyMarkerMatches(ready_path, marker) && deployed_matches &&
        PrepareNativeLibraries(assets.apk_path, assets.library_path, false)) {
        LOGI("runtime-cache-v3 reuse: marker identity matched, uuid=%s, abi=%s, apk=%s",
            src_uuid.c_str(), abi, assets.apk_path.c_str());
        return true;
    }

    LOGI("runtime-cache-v3 refresh: changed or incomplete cache, uuid=%s, abi=%s, apk=%s",
        src_uuid.c_str(), abi, assets.apk_path.c_str());
    if (!RemoveTree(runtime_dir) || mkdir(runtime_dir.c_str(), 0700) != 0) {
        LOGE("runtime-cache-v3: create runtime directory failed: %s", strerror(errno));
        return false;
    }
    if (!CopyModuleApk(module_apk_fd, assets.apk_path) ||
        !SameApkContent(module_apk_fd, assets.apk_path) ||
        mkdir(assets.library_path.c_str(), 0700) != 0 ||
        !PrepareNativeLibraries(assets.apk_path, assets.library_path, true) ||
        !WriteReadyMarker(ready_path, marker)) {
        LOGE("runtime-cache-v3: deployment incomplete; cache will be retried on next start");
        return false;
    }
    LOGI("runtime-cache-v3 deployed: verified APK and native libraries, uuid=%s, abi=%s, apk=%s",
        src_uuid.c_str(), abi, assets.apk_path.c_str());
    return true;
}

} // namespace qfun
