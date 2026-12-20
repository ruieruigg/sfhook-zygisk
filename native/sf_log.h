#pragma once
#include <android/log.h>
#include <sys/system_properties.h>

static inline int sf_log_on(void) {
    char v[8];
    if (__system_property_get("persist.sfhook.log", v) <= 0) return 0;
    return v[0] == '1';
}

#define SFL_LOGI(tag, ...) do { if (sf_log_on()) __android_log_print(ANDROID_LOG_INFO, tag, __VA_ARGS__); } while (0)
#define SFL_LOGE(tag, ...) do { if (sf_log_on()) __android_log_print(ANDROID_LOG_ERROR, tag, __VA_ARGS__); } while (0)
