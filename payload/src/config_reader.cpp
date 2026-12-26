// Config Reader - Read mock location from shared file

#include <jni.h>
#include <android/log.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define LOG_TAG "GhostLocConfig"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Config file path (shared with app)
#define CONFIG_FILE "/data/local/tmp/ghostloc_config.txt"

/**
 * Parse simple key=value format:
 *   lat=24.920843
 *   lng=102.46534
 *   acc=5.0
 */
static bool parse_keyvalue(const char* content, double* lat, double* lng, float* accuracy) {
    char line[256];
    const char* p = content;
    int linelen = 0;

    *lat = 24.920843; *lng = 102.46534; *accuracy = 5.0f;

    while (*p) {
        // Collect line
        linelen = 0;
        while (*p && *p != '\n' && linelen < 255) {
            line[linelen++] = *p++;
        }
        line[linelen] = '\0';
        if (*p == '\n') p++;

        // Parse key=value
        char* eq = strchr(line, '=');
        if (!eq) continue;
        *eq = '\0';
        char* key = line;
        char* val = eq + 1;

        // Trim key whitespace
        while (*key == ' ' || *key == '\t') key++;
        char* kend = eq - 1;
        while (kend > key && (*kend == ' ' || *kend == '\t' || *kend == '\r')) *kend-- = '\0';

        // Trim value whitespace
        while (*val == ' ' || *val == '\t') val++;

        if (strcmp(key, "lat") == 0) {
            *lat = strtod(val, NULL);
        } else if (strcmp(key, "lng") == 0) {
            *lng = strtod(val, NULL);
        } else if (strcmp(key, "acc") == 0) {
            *accuracy = (float)strtod(val, NULL);
        }
    }
    return true;
}

/**
 * Simple JSON parser for {"lat": 24.920843, "lng": 102.46534, "accuracy": 5.0}
 */
static bool parse_simple_json(const char* content, double* lat, double* lng, float* accuracy) {
    const char* p = content;
    char key[64];
    double value;

    *lat = 24.920843; *lng = 102.46534; *accuracy = 5.0f;

    while (*p) {
        while (*p == ' ' || *p == '\t' || *p == '\n' || *p == '\r') p++;
        if (*p == '\0') break;
        if (*p == '"') {
            p++;
            int i = 0;
            while (*p && *p != '"' && i < 63) { key[i++] = *p++; }
            key[i] = '\0';
            if (*p == '"') p++;
            while (*p && (*p == ' ' || *p == '\t' || *p == ':' || *p == ',')) p++;
            if (*p == '-' || (*p >= '0' && *p <= '9')) {
                value = strtod(p, (char**)&p);
                if (strcmp(key, "lat") == 0) *lat = value;
                else if (strcmp(key, "lng") == 0) *lng = value;
                else if (strcmp(key, "accuracy") == 0) *accuracy = (float)value;
            }
        } else { p++; }
    }
    return true;
}

/**
 * Load mock configuration from shared file
 */
bool load_mock_config(double* lat, double* lng, float* accuracy) {
    FILE* fp = fopen(CONFIG_FILE, "r");
    if (!fp) {
        LOGI("Config file not found: %s (using defaults)", CONFIG_FILE);
        return false;
    }

    // Read file content
    char content[1024];
    size_t n = fread(content, 1, sizeof(content) - 1, fp);
    fclose(fp);

    if (n == 0) {
        LOGE("Config file empty");
        return false;
    }
    content[n] = '\0';

    LOGI("Config content: %s", content);

    // Try key=value format first, then JSON
    if (parse_keyvalue(content, lat, lng, accuracy)) {
        LOGI("Parsed key=value format: lat=%f lng=%f acc=%f", *lat, *lng, *accuracy);
        return true;
    }
    if (parse_simple_json(content, lat, lng, accuracy)) {
        LOGI("Parsed JSON format: lat=%f lng=%f acc=%f", *lat, *lng, *accuracy);
        return true;
    }
    return false;
}

/**
 * Save mock configuration to shared file (called from app)
 */
JNIEXPORT void JNICALL
Java_com_ghostlocation_PayloadConfig_saveMockConfig(
    JNIEnv* env,
    jclass clazz,
    jdouble lat,
    jdouble lng,
    jfloat accuracy
) {
    FILE* fp = fopen(CONFIG_FILE, "w");
    if (!fp) {
        LOGE("Failed to open config file for writing: %s", CONFIG_FILE);
        return;
    }

    fprintf(fp, "{\"lat\": %.6f, \"lng\": %.6f, \"accuracy\": %.2f}\n", lat, lng, accuracy);
    fclose(fp);

    LOGI("Saved mock config: lat=%f, lng=%f, accuracy=%f", lat, lng, accuracy);
}
