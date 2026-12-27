/*
 * remc_launcher — tiny `java` replacement, packaged as jniLibs/arm64-v8a/libremc_launcher.so and exec'd
 * from nativeLibraryDir as a child process.
 *
 * Why: the stock `java` launcher (libjli) finds its JRE from /proc/self/exe, which is impossible when the
 * binary lives in the flat nativeLibraryDir. We skip libjli entirely: dlopen(libjvm.so) and create the VM
 * with explicit -Djava.home etc., then call main(). stdin/stdout/stderr stay plain pipes for the parent.
 *
 * usage: libremc_launcher.so <path/to/libjvm.so> [-Dx=y|-Xmx..|...]  --main <pkg.Class> [app args...]
 */
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <errno.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <string.h>

typedef jint (*CreateVM)(JavaVM **, void **, void *);

/* REMC_DEBUG=1 -> diagnostics to stderr. REMC_JAVA_HOME is only used there. */
static const char *remc_home;
static int dbg;

static struct {
    const char *libjvm;
    int nopts;
    char **opts;
    const char *mainclass;
    int nargs;
    char **args;
    int rc;
} g;

/* UTF-8 -> String through new String(byte[], "UTF-8"): NewStringUTF wants *modified* UTF-8 and mangles emoji in folder names. */
static jstring utf8(JNIEnv *env, jclass sc, const char *s) {
    jsize n = (jsize)strlen(s);
    jmethodID ctor = (*env)->GetMethodID(env, sc, "<init>", "([BLjava/lang/String;)V");
    jbyteArray b = (*env)->NewByteArray(env, n);
    if (!ctor || !b) return NULL;
    (*env)->SetByteArrayRegion(env, b, 0, n, (const jbyte *)s);
    jstring cs = (*env)->NewStringUTF(env, "UTF-8");
    jstring r = (*env)->NewObject(env, sc, ctor, b, cs);
    (*env)->DeleteLocalRef(env, cs);
    (*env)->DeleteLocalRef(env, b);
    return r;
}

static void *run(void *unused) {
    (void)unused;
    void *h = dlopen(g.libjvm, RTLD_NOW | RTLD_GLOBAL);
    if (!h) { fprintf(stderr, "remc_launcher: dlopen(%s) failed: %s\n", g.libjvm, dlerror()); g.rc = 10; return NULL; }
    CreateVM create = (CreateVM)dlsym(h, "JNI_CreateJavaVM");
    if (!create) { fprintf(stderr, "remc_launcher: JNI_CreateJavaVM not found: %s\n", dlerror()); g.rc = 11; return NULL; }

    if (dbg) {
        char p[4096]; struct stat st;
        snprintf(p, sizeof p, "%s/lib/modules", remc_home ? remc_home : "(unset)");
        int r = stat(p, &st);
        fprintf(stderr, "remc: stat(%s) = %d (errno %d: %s)\n", p, r, r ? errno : 0, r ? strerror(errno) : "ok");
        r = stat(g.libjvm, &st);
        fprintf(stderr, "remc: stat(%s) = %d, loaded libjvm handle=%p\n", g.libjvm, r, h);
        Dl_info di;
        if (dladdr(create, &di)) fprintf(stderr, "remc: dladdr(JNI_CreateJavaVM) dli_fname=%s\n", di.dli_fname ? di.dli_fname : "(null)");
    }
    JavaVMOption *vo = calloc(g.nopts ? g.nopts : 1, sizeof(JavaVMOption));
    for (int i = 0; i < g.nopts; i++) vo[i].optionString = g.opts[i];
    JavaVMInitArgs va = { .version = 0x00010008 /* JNI_VERSION_1_8; missing from Android jni.h */, .nOptions = g.nopts, .options = vo, .ignoreUnrecognized = JNI_FALSE };

    JavaVM *vm = NULL; JNIEnv *env = NULL;
    jint r = create(&vm, (void **)&env, &va);
    if (r != JNI_OK) { fprintf(stderr, "remc_launcher: JNI_CreateJavaVM failed: %d\n", r); g.rc = 12; return NULL; }

    char *cn = strdup(g.mainclass);
    for (char *p = cn; *p; p++) if (*p == '.') *p = '/';
    jclass cls = (*env)->FindClass(env, cn);
    if (!cls) { fprintf(stderr, "remc_launcher: main class not found: %s\n", cn); (*env)->ExceptionDescribe(env); g.rc = 13; goto done; }
    jmethodID mid = (*env)->GetStaticMethodID(env, cls, "main", "([Ljava/lang/String;)V");
    if (!mid) { fprintf(stderr, "remc_launcher: no main(String[]) in %s\n", cn); (*env)->ExceptionDescribe(env); g.rc = 14; goto done; }
    jclass sc = (*env)->FindClass(env, "java/lang/String");
    jobjectArray arr = (*env)->NewObjectArray(env, g.nargs, sc, NULL);
    for (int i = 0; i < g.nargs; i++) {
        jstring s = utf8(env, sc, g.args[i]);
        (*env)->SetObjectArrayElement(env, arr, i, s);
        (*env)->DeleteLocalRef(env, s);
    }
    (*env)->CallStaticVoidMethod(env, cls, mid, arr);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionDescribe(env); g.rc = 1; }
done:
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*vm)->DetachCurrentThread(vm);
    (*vm)->DestroyJavaVM(vm);   /* blocks until all non-daemon Java threads end */
    return NULL;
}

int main(int argc, char **argv) {
    setvbuf(stdout, NULL, _IONBF, 0);
    setvbuf(stderr, NULL, _IONBF, 0);
    if (argc < 4) { fprintf(stderr, "usage: %s <libjvm.so> [jvm opts] --main <class> [args]\n", argv[0]); return 2; }
    g.libjvm = argv[1];
    remc_home = getenv("REMC_JAVA_HOME");
    dbg = getenv("REMC_DEBUG") != NULL;
    int i = 2;
    g.opts = &argv[2];
    while (i < argc && strcmp(argv[i], "--main") != 0) i++;
    g.nopts = i - 2;
    if (i + 1 >= argc) { fprintf(stderr, "remc_launcher: missing --main <class>\n"); return 2; }
    g.mainclass = argv[i + 1];
    g.args = &argv[i + 2];
    g.nargs = argc - (i + 2);

    /* The JVM must not run on the primordial thread (small, non-growable stack) — same as the stock launcher. */
    pthread_attr_t at; pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 16u * 1024 * 1024);
    pthread_t t;
    if (pthread_create(&t, &at, run, NULL) != 0) { perror("pthread_create"); return 3; }
    pthread_join(t, NULL);
    return g.rc;
}
