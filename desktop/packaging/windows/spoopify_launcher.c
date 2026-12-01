#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <shellapi.h>
#include <shobjidl.h>
#include <stdlib.h>
#include <string.h>
#include <wchar.h>
#include "jni.h"

typedef jint (JNICALL *CreateJavaVMFn)(JavaVM **pvm, void **penv, void *args);

static void show_error(const wchar_t *msg) {
    MessageBoxW(NULL, msg, L"Spoopify Desktop", MB_OK | MB_ICONERROR);
}

static char *wide_to_codepage(UINT cp, const wchar_t *wstr) {
    int len = WideCharToMultiByte(cp, 0, wstr, -1, NULL, 0, NULL, NULL);
    if (len <= 0) return NULL;
    char *buf = (char *)malloc((size_t)len);
    if (!buf) return NULL;
    WideCharToMultiByte(cp, 0, wstr, -1, buf, len, NULL, NULL);
    return buf;
}

static char *make_option_w(const wchar_t *prefix, const wchar_t *value) {
    size_t total = wcslen(prefix) + wcslen(value) + 1;
    wchar_t *wbuf = (wchar_t *)malloc(total * sizeof(wchar_t));
    if (!wbuf) return NULL;
    wcscpy(wbuf, prefix);
    wcscat(wbuf, value);
    /* JVM options parsed by JNI_CreateJavaVM use system ACP / platform encoding on Windows */
    char *opt = wide_to_codepage(CP_ACP, wbuf);
    free(wbuf);
    return opt;
}

static void prepend_path_env(const wchar_t *binDir, const wchar_t *rtBinDir) {
    DWORD curLen = GetEnvironmentVariableW(L"PATH", NULL, 0);
    size_t extraLen = wcslen(binDir) + wcslen(rtBinDir) + 8;
    wchar_t *nextPath = (wchar_t *)malloc((curLen + extraLen) * sizeof(wchar_t));
    if (!nextPath) return;
    wcscpy(nextPath, binDir);
    wcscat(nextPath, L";");
    wcscat(nextPath, rtBinDir);
    if (curLen > 0) {
        wchar_t *oldPath = (wchar_t *)malloc(curLen * sizeof(wchar_t));
        if (oldPath) {
            if (GetEnvironmentVariableW(L"PATH", oldPath, curLen) > 0) {
                wcscat(nextPath, L";");
                wcscat(nextPath, oldPath);
            }
            free(oldPath);
        }
    }
    SetEnvironmentVariableW(L"PATH", nextPath);
    free(nextPath);
}

static wchar_t *build_classpath_w(const wchar_t *appDir) {
    wchar_t pattern[4096];
    _snwprintf(pattern, 4096, L"%ls\\*.jar", appDir);

    WIN32_FIND_DATAW ffd;
    HANDLE hFind = FindFirstFileW(pattern, &ffd);
    if (hFind == INVALID_HANDLE_VALUE) return NULL;

    size_t cap = 16384;
    size_t len = 0;
    wchar_t *cp = (wchar_t *)malloc(cap * sizeof(wchar_t));
    if (!cp) {
        FindClose(hFind);
        return NULL;
    }
    cp[0] = L'\0';

    do {
        if (ffd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) continue;
        size_t entryLen = wcslen(appDir) + 1 + wcslen(ffd.cFileName) + 2;
        if (len + entryLen + 1 >= cap) {
            while (len + entryLen + 1 >= cap) cap *= 2;
            wchar_t *grown = (wchar_t *)realloc(cp, cap * sizeof(wchar_t));
            if (!grown) {
                free(cp);
                FindClose(hFind);
                return NULL;
            }
            cp = grown;
        }
        if (len > 0) {
            cp[len++] = L';';
            cp[len] = L'\0';
        }
        len += (size_t)_snwprintf(cp + len, cap - len, L"%ls\\%ls", appDir, ffd.cFileName);
    } while (FindNextFileW(hFind, &ffd));

    FindClose(hFind);
    return len > 0 ? cp : (free(cp), NULL);
}

static void preload_runtime_dll(const wchar_t *rtBinDir, const wchar_t *name) {
    wchar_t dllPath[4096];
    _snwprintf(dllPath, 4096, L"%ls\\%ls", rtBinDir, name);
    LoadLibraryW(dllPath);
}

int WINAPI WinMain(HINSTANCE hInst, HINSTANCE hPrev, LPSTR lpCmdLine, int nCmdShow) {
    (void)hInst;
    (void)hPrev;
    (void)lpCmdLine;
    (void)nCmdShow;

    SetCurrentProcessExplicitAppUserModelID(L"Spoopify.Desktop.App");

    wchar_t exePath[4096];
    DWORD pathLen = GetModuleFileNameW(NULL, exePath, 4096);
    if (pathLen == 0 || pathLen >= 4096) {
        show_error(L"Failed to resolve Spoopify executable path.");
        return 1;
    }

    wchar_t *lastSlash = wcsrchr(exePath, L'\\');
    if (!lastSlash) {
        show_error(L"Invalid Spoopify installation path.");
        return 1;
    }
    *lastSlash = L'\0';
    const wchar_t *appRoot = exePath;

    SetEnvironmentVariableW(L"SPOOPIFY_APP_DIR", appRoot);

    wchar_t appDir[4096];
    wchar_t resDir[4096];
    wchar_t binDir[4096];
    wchar_t rtBinDir[4096];
    wchar_t jvmDllPath[4096];

    _snwprintf(appDir, 4096, L"%ls\\app", appRoot);
    _snwprintf(resDir, 4096, L"%ls\\app\\resources", appRoot);
    _snwprintf(binDir, 4096, L"%ls\\bin", appRoot);
    _snwprintf(rtBinDir, 4096, L"%ls\\runtime\\bin", appRoot);
    _snwprintf(jvmDllPath, 4096, L"%ls\\runtime\\bin\\server\\jvm.dll", appRoot);

    if (GetFileAttributesW(jvmDllPath) == INVALID_FILE_ATTRIBUTES) {
        _snwprintf(jvmDllPath, 4096, L"%ls\\runtime\\bin\\client\\jvm.dll", appRoot);
        if (GetFileAttributesW(jvmDllPath) == INVALID_FILE_ATTRIBUTES) {
            show_error(L"Bundled Java runtime (jvm.dll) is missing from the Spoopify folder.");
            return 1;
        }
    }

    wchar_t *classpathW = build_classpath_w(appDir);
    if (!classpathW) {
        show_error(L"Spoopify application JAR files are missing from the app folder.");
        return 1;
    }

    SetDllDirectoryW(rtBinDir);
    prepend_path_env(binDir, rtBinDir);

    /* Ensure bundled VC++ CRT and JLI dependencies inside runtime\bin resolve first */
    preload_runtime_dll(rtBinDir, L"vcruntime140.dll");
    preload_runtime_dll(rtBinDir, L"vcruntime140_1.dll");
    preload_runtime_dll(rtBinDir, L"msvcp140.dll");
    preload_runtime_dll(rtBinDir, L"jli.dll");

    HMODULE jvmLib = LoadLibraryExW(jvmDllPath, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
    if (!jvmLib) {
        jvmLib = LoadLibraryW(jvmDllPath);
    }
    if (!jvmLib) {
        free(classpathW);
        show_error(L"Failed to load the bundled Java Virtual Machine (jvm.dll).");
        return 1;
    }

    CreateJavaVMFn createJvm = (CreateJavaVMFn)(void *)GetProcAddress(jvmLib, "JNI_CreateJavaVM");
    if (!createJvm) {
        free(classpathW);
        show_error(L"Failed to locate JNI_CreateJavaVM inside jvm.dll.");
        return 1;
    }

    JavaVMOption options[12];
    int nOpts = 0;
    options[nOpts++].optionString = make_option_w(L"-Djava.class.path=", classpathW);
    options[nOpts++].optionString = make_option_w(L"-Dspoopify.app.dir=", appRoot);
    options[nOpts++].optionString = make_option_w(L"-Dcompose.application.resources.dir=", resDir);
    options[nOpts++].optionString = make_option_w(L"-Dskiko.library.path=", appDir);
    options[nOpts++].optionString = _strdup("-Dcompose.application.configure.swing.globals=true");
    options[nOpts++].optionString = _strdup("-Djpackage.app-version=1.0.0");
    options[nOpts++].optionString = _strdup("-Dfile.encoding=UTF-8");
    options[nOpts++].optionString = _strdup("-Dsun.java2d.dpiaware=true");
    options[nOpts++].optionString = _strdup("-Xmx1024m");
    options[nOpts++].optionString = _strdup("-XX:+UseG1GC");
    options[nOpts++].optionString = _strdup("--add-opens=java.desktop/sun.awt=ALL-UNNAMED");
    options[nOpts++].optionString = _strdup("--add-opens=java.desktop/java.awt.peer=ALL-UNNAMED");
    for (int i = 0; i < nOpts; i++) options[i].extraInfo = NULL;

    JavaVMInitArgs vmArgs;
    vmArgs.version = JNI_VERSION_10;
    vmArgs.nOptions = nOpts;
    vmArgs.options = options;
    vmArgs.ignoreUnrecognized = JNI_TRUE;

    JavaVM *vm = NULL;
    JNIEnv *env = NULL;
    jint createRes = createJvm(&vm, (void **)&env, &vmArgs);

    free(classpathW);
    for (int i = 0; i < nOpts; i++) free(options[i].optionString);

    if (createRes != JNI_OK || !vm || !env) {
        show_error(L"Failed to start the Spoopify Java runtime.");
        return 1;
    }

    jclass mainCls = (*env)->FindClass(env, "com/spoopify/music/desktop/MainKt");
    if (!mainCls) {
        show_error(L"Could not find Spoopify entry class (MainKt).");
        (*vm)->DestroyJavaVM(vm);
        return 1;
    }

    jmethodID mainMethod = (*env)->GetStaticMethodID(env, mainCls, "main", "([Ljava/lang/String;)V");
    if (!mainMethod) {
        show_error(L"Could not find Spoopify main method.");
        (*vm)->DestroyJavaVM(vm);
        return 1;
    }

    int argc = 0;
    LPWSTR *argv = CommandLineToArgvW(GetCommandLineW(), &argc);
    int javaArgCount = (argv && argc > 1) ? (argc - 1) : 0;

    jclass strCls = (*env)->FindClass(env, "java/lang/String");
    jobjectArray jArgs = (*env)->NewObjectArray(env, (jsize)javaArgCount, strCls, NULL);
    if (jArgs && argv) {
        for (int i = 1; i < argc; i++) {
            jstring jstr = (*env)->NewString(env, (const jchar *)argv[i], (jsize)wcslen(argv[i]));
            if (jstr) {
                (*env)->SetObjectArrayElement(env, jArgs, (jsize)(i - 1), jstr);
                (*env)->DeleteLocalRef(env, jstr);
            }
        }
    }
    if (argv) LocalFree(argv);

    (*env)->CallStaticVoidMethod(env, mainCls, mainMethod, jArgs);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }

    (*vm)->DestroyJavaVM(vm);
    return 0;
}
