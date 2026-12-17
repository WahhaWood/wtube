// JNI entry for byedpi, adapted from romanvht/ByeByeDPI (GPL-3.0). byedpi keeps its state in globals, so the
// proxy runs once per process: the :dpi processes are killed to stop it or to change the strategy.
#include <dlfcn.h>
#include <errno.h>
#include <jni.h>
#include <pthread.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <stdlib.h>
#include <string.h>

#include "byedpi/error.h"

int main(int argc, char **argv);

static pthread_mutex_t proxy_mutex = PTHREAD_MUTEX_INITIALIZER;
static int proxy_started;
unsigned char wtube_backend_token[32];

// Valid only while main() is executing on the one JNI caller thread.
static JNIEnv *ready_env;
static jobject ready_callback;
static jmethodID ready_method;

int wtube_listener_ready(int listener) {
    struct sockaddr_in address = {0};
    socklen_t size = sizeof(address);
    if (!ready_env || !ready_method || getsockname(listener, (struct sockaddr *)&address, &size)
            || address.sin_family != AF_INET || address.sin_addr.s_addr != htonl(INADDR_LOOPBACK)
            || address.sin_port == 0) {
        return 0;
    }
    (*ready_env)->CallVoidMethod(ready_env, ready_callback, ready_method, (jint)ntohs(address.sin_port));
    return !(*ready_env)->ExceptionCheck(ready_env);
}

// Linked in place of daemon(3) with --wrap: forking from an app process is never wanted.
int __wrap_daemon(__attribute__((unused)) int nochdir, __attribute__((unused)) int noclose) {
    errno = EPERM;
    return -1;
}

// Blocks while the proxy serves; returns byedpi's exit code, or -1 if this process already ran it.
JNIEXPORT jint JNICALL
Java_dev_wahha_wtube_dpi_ByeDpi_run(JNIEnv *env, __attribute__((unused)) jobject thiz, jobjectArray args, jbyteArray launch_token, jobject callback) {
    pthread_mutex_lock(&proxy_mutex);
    int used = proxy_started;
    proxy_started = 1;
    pthread_mutex_unlock(&proxy_mutex);
    if (used) {
        LOG(LOG_E, "proxy already ran in this process");
        return -1;
    }

    if (!launch_token || (*env)->GetArrayLength(env, launch_token) != sizeof(wtube_backend_token)) return -1;
    (*env)->GetByteArrayRegion(env, launch_token, 0, sizeof(wtube_backend_token), (jbyte *)wtube_backend_token);
    if ((*env)->ExceptionCheck(env)) return -1;

    int argc = (*env)->GetArrayLength(env, args);
    char **argv = calloc(argc + 1, sizeof(char *));
    int result = -1;
    if (!argv) {
        return result;
    }
    for (int i = 0; i < argc; i++) {
        jstring arg = (jstring) (*env)->GetObjectArrayElement(env, args, i);
        if (!arg) {
            goto cleanup;
        }
        const char *chars = (*env)->GetStringUTFChars(env, arg, NULL);
        if (chars) {
            argv[i] = strdup(chars);
            (*env)->ReleaseStringUTFChars(env, arg, chars);
        }
        (*env)->DeleteLocalRef(env, arg);
        if (!argv[i]) {
            goto cleanup;
        }
    }

    jclass callback_class = (*env)->GetObjectClass(env, callback);
    if (!callback_class) goto cleanup;
    ready_method = (*env)->GetMethodID(env, callback_class, "onListening", "(I)V");
    (*env)->DeleteLocalRef(env, callback_class);
    if (!ready_method) goto cleanup;
    ready_env = env;
    ready_callback = callback;

    // byedpi logs every socket event at debug/verbose: thousands of lines a minute while a video plays.
    // __android_log_set_minimum_priority exists from Android 11; older phones keep the noise.
    int32_t (*set_minimum)(int32_t) = (int32_t (*)(int32_t)) dlsym(RTLD_DEFAULT, "__android_log_set_minimum_priority");
    if (set_minimum) set_minimum(ANDROID_LOG_INFO);
    LOG(LOG_E, "starting proxy with %d args", argc);
    result = main(argc, argv);
    LOG(LOG_E, "proxy returned %d", result);

cleanup:
    memset(wtube_backend_token, 0, sizeof(wtube_backend_token));
    ready_env = NULL;
    ready_callback = NULL;
    ready_method = NULL;
    for (int i = 0; i < argc; i++) free(argv[i]);
    free(argv);
    return result;
}
