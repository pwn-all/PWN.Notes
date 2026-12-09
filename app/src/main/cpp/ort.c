// Мост к ONNX Runtime для проверки текста.
//
// Свой рантайм приложение не везёт: его уже привозит распознавание речи (sherpa-onnx), и второй
// такой же занял бы в каждом APK ещё два десятка мегабайт. Официальная Java-обёртка ORT с ним
// не уживается: её JNI требует `OrtGetApiBase@VERS_<своя версия>`, а у sherpa версия другая, и
// загрузчик Android такую библиотеку просто не откроет. Поэтому здесь библиотека берётся через
// dlopen, а функция — через dlsym без версии: так мост работает с любым ORT, какой приедет.
//
// Заголовки ORT не нужны: `OrtApi` — это таблица указателей на функции, которая со времён 1.0
// только дописывается в конец. Номера ниже взяты из onnxruntime_c_api.h и не меняются никогда;
// все функции отсюда есть уже в первой версии API, поэтому её и просим.

#include <dlfcn.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef struct OrtStatus OrtStatus;
typedef struct OrtEnv OrtEnv;
typedef struct OrtSession OrtSession;
typedef struct OrtSessionOptions OrtSessionOptions;
typedef struct OrtValue OrtValue;
typedef struct OrtAllocator OrtAllocator;
typedef struct OrtTensorTypeAndShapeInfo OrtTensorTypeAndShapeInfo;

typedef struct {
    const void *const *(*GetApi)(uint32_t version);
    const char *(*GetVersionString)(void);
} OrtApiBase;

// Номера функций в OrtApi.
enum {
    GET_ERROR_MESSAGE = 2,
    CREATE_ENV = 3,
    CREATE_SESSION = 7,
    RUN = 9,
    CREATE_SESSION_OPTIONS = 10,
    SET_INTRA_OP_NUM_THREADS = 24,
    SESSION_GET_INPUT_COUNT = 30,
    SESSION_GET_OUTPUT_COUNT = 31,
    SESSION_GET_INPUT_NAME = 36,
    SESSION_GET_OUTPUT_NAME = 37,
    CREATE_TENSOR_AS_ORT_VALUE = 48,
    GET_TENSOR_MUTABLE_DATA = 51,
    GET_TENSOR_ELEMENT_TYPE = 60,
    GET_DIMENSIONS_COUNT = 61,
    GET_DIMENSIONS = 62,
    GET_TENSOR_SHAPE_ELEMENT_COUNT = 64,
    GET_TENSOR_TYPE_AND_SHAPE = 65,
    ALLOCATOR_FREE = 76,
    GET_ALLOCATOR_WITH_DEFAULT_OPTIONS = 78,
    RELEASE_ENV = 92,
    RELEASE_STATUS = 93,
    RELEASE_SESSION = 95,
    RELEASE_VALUE = 96,
    RELEASE_TENSOR_TYPE_AND_SHAPE_INFO = 99,
    RELEASE_SESSION_OPTIONS = 100,
};

enum { LOGGING_LEVEL_ERROR = 3, TENSOR_FLOAT = 1, TENSOR_INT64 = 7 };

#define FN(index, type) ((type) api[index])

static const void *const *api;
static OrtEnv *env;
static OrtAllocator *allocator;

// Строки из модели — имена входов, текст ошибок ORT с именами узлов — уходят в Java как Modified
// UTF-8, а ONNX их кодировку не проверяет. На оборванной последовательности старый ART читает
// мимо конца строки, а CheckJNI в отладочной сборке роняет процесс. Байты не из знака — «?».
static void mutf8(char *text) {
    for (unsigned char *s = (unsigned char *) text; *s != 0;) {
        size_t size = *s < 0x80 ? 1 : *s < 0xC0 ? 0 : *s < 0xE0 ? 2 : *s < 0xF0 ? 3 : *s < 0xF8 ? 4 : 0;
        size_t ok = 1;
        while (ok < size && (s[ok] & 0xC0) == 0x80) ok++;
        if (ok == size) s += size;
        else *s++ = '?';
    }
}

static void throw_state(JNIEnv *jni, const char *message) {
    jclass error = (*jni)->FindClass(jni, "java/lang/IllegalStateException");
    // NULL — исключение уже летит, второе поверх бросать нельзя.
    if (error != NULL) (*jni)->ThrowNew(jni, error, message);
}

// Ошибка ORT становится исключением в Kotlin. true — ошибка была, дальше идти нельзя.
static int failed(JNIEnv *jni, OrtStatus *status) {
    if (status == NULL) return 0;
    char *message = strdup(FN(GET_ERROR_MESSAGE, const char *(*)(const OrtStatus *))(status));
    if (message != NULL) mutf8(message);
    throw_state(jni, message != NULL ? message : "out of memory");
    free(message);
    FN(RELEASE_STATUS, void (*)(OrtStatus *))(status);
    return 1;
}

JNIEXPORT jboolean JNICALL
Java_com_pwnall_note_Ort_start(JNIEnv *jni, jclass cls) {
    (void) cls;
    if (env != NULL) return JNI_TRUE;
    void *library = dlopen("libonnxruntime.so", RTLD_NOW);
    if (library == NULL) return JNI_FALSE;
    const OrtApiBase *(*base)(void) = (const OrtApiBase *(*)(void)) dlsym(library, "OrtGetApiBase");
    if (base == NULL) return JNI_FALSE;
    api = base()->GetApi(1);
    if (api == NULL) return JNI_FALSE;
    OrtEnv *created = NULL;
    OrtStatus *status = FN(CREATE_ENV, OrtStatus *(*)(int, const char *, OrtEnv **))(
        LOGGING_LEVEL_ERROR, "notes", &created);
    if (failed(jni, status)) return JNI_FALSE;
    status = FN(GET_ALLOCATOR_WITH_DEFAULT_OPTIONS, OrtStatus *(*)(OrtAllocator **))(&allocator);
    if (failed(jni, status)) {
        FN(RELEASE_ENV, void (*)(OrtEnv *))(created);
        return JNI_FALSE;
    }
    env = created;
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL
Java_com_pwnall_note_Ort_open(JNIEnv *jni, jclass cls, jstring path, jint threads) {
    (void) cls;
    OrtSessionOptions *options = NULL;
    if (failed(jni, FN(CREATE_SESSION_OPTIONS, OrtStatus *(*)(OrtSessionOptions **))(&options))) return 0;
    OrtSession *session = NULL;
    if (!failed(jni, FN(SET_INTRA_OP_NUM_THREADS, OrtStatus *(*)(OrtSessionOptions *, int))(options, threads))) {
        const char *file = (*jni)->GetStringUTFChars(jni, path, NULL);
        // NULL — не хватило памяти, и исключение об этом уже летит в Kotlin.
        if (file != NULL) {
            OrtStatus *status = FN(CREATE_SESSION,
                OrtStatus *(*)(const OrtEnv *, const char *, const OrtSessionOptions *, OrtSession **))(
                env, file, options, &session);
            (*jni)->ReleaseStringUTFChars(jni, path, file);
            failed(jni, status);
        }
    }
    FN(RELEASE_SESSION_OPTIONS, void (*)(OrtSessionOptions *))(options);
    return (jlong) (intptr_t) session;
}

JNIEXPORT void JNICALL
Java_com_pwnall_note_Ort_close(JNIEnv *jni, jclass cls, jlong session) {
    (void) jni;
    (void) cls;
    if (session != 0) FN(RELEASE_SESSION, void (*)(OrtSession *))((OrtSession *) (intptr_t) session);
}

// Имена входов или выходов сессии: по ним и подаются тензоры.
static jobjectArray names(JNIEnv *jni, jlong handle, int count_fn, int name_fn) {
    OrtSession *session = (OrtSession *) (intptr_t) handle;
    size_t count = 0;
    if (failed(jni, FN(count_fn, OrtStatus *(*)(const OrtSession *, size_t *))(session, &count))) return NULL;
    jclass string = (*jni)->FindClass(jni, "java/lang/String");
    jobjectArray out = string == NULL ? NULL : (*jni)->NewObjectArray(jni, (jsize) count, string, NULL);
    if (out == NULL) return NULL;
    for (size_t i = 0; i < count; i++) {
        char *name = NULL;
        OrtStatus *status = FN(name_fn, OrtStatus *(*)(const OrtSession *, size_t, OrtAllocator *, char **))(
            session, i, allocator, &name);
        if (failed(jni, status)) return NULL;
        mutf8(name);
        jstring text = (*jni)->NewStringUTF(jni, name);
        FN(ALLOCATOR_FREE, OrtStatus *(*)(OrtAllocator *, void *))(allocator, name);
        if (text == NULL) return NULL;
        (*jni)->SetObjectArrayElement(jni, out, (jsize) i, text);
        // Имён модель объявляет сколько хочет, а локальные ссылки копятся до выхода в Kotlin.
        (*jni)->DeleteLocalRef(jni, text);
    }
    return out;
}

JNIEXPORT jobjectArray JNICALL
Java_com_pwnall_note_Ort_inputs(JNIEnv *jni, jclass cls, jlong session) {
    (void) cls;
    return names(jni, session, SESSION_GET_INPUT_COUNT, SESSION_GET_INPUT_NAME);
}

JNIEXPORT jobjectArray JNICALL
Java_com_pwnall_note_Ort_outputs(JNIEnv *jni, jclass cls, jlong session) {
    (void) cls;
    return names(jni, session, SESSION_GET_OUTPUT_COUNT, SESSION_GET_OUTPUT_NAME);
}

// Тензор int64 заданной формы. Память выделяет и потом освобождает сам ORT.
JNIEXPORT jlong JNICALL
Java_com_pwnall_note_Ort_tensor(JNIEnv *jni, jclass cls, jlongArray data, jlongArray shape) {
    (void) cls;
    jsize rank = (*jni)->GetArrayLength(jni, shape);
    jlong *dims = (*jni)->GetLongArrayElements(jni, shape, NULL);
    if (dims == NULL) return 0;
    // Место ORT выделяет по форме, а копируется столько чисел, сколько в data: не сошлись —
    // запись мимо буфера.
    int64_t size = 1;
    for (jsize i = 0; i < rank && size >= 0; i++) {
        if (dims[i] < 0 || __builtin_mul_overflow(size, dims[i], &size)) size = -1;
    }
    if (size != (*jni)->GetArrayLength(jni, data)) {
        (*jni)->ReleaseLongArrayElements(jni, shape, dims, JNI_ABORT);
        throw_state(jni, "tensor shape");
        return 0;
    }
    OrtValue *value = NULL;
    OrtStatus *status = FN(CREATE_TENSOR_AS_ORT_VALUE,
        OrtStatus *(*)(OrtAllocator *, const int64_t *, size_t, int, OrtValue **))(
        allocator, (const int64_t *) dims, (size_t) rank, TENSOR_INT64, &value);
    (*jni)->ReleaseLongArrayElements(jni, shape, dims, JNI_ABORT);
    if (failed(jni, status)) return 0;
    void *target = NULL;
    if (failed(jni, FN(GET_TENSOR_MUTABLE_DATA, OrtStatus *(*)(OrtValue *, void **))(value, &target))) {
        FN(RELEASE_VALUE, void (*)(OrtValue *))(value);
        return 0;
    }
    (*jni)->GetLongArrayRegion(jni, data, 0, (jsize) size, (jlong *) target);
    return (jlong) (intptr_t) value;
}

static int64_t *shape_of(JNIEnv *jni, OrtValue *value, int *type, size_t *rank, size_t *count);

// Тензор float32 заданной формы — вход моделей распознавания текста на снимке. Как у [tensor]: память у ORT.
JNIEXPORT jlong JNICALL
Java_com_pwnall_note_Ort_tensorFloat(JNIEnv *jni, jclass cls, jfloatArray data, jlongArray shape) {
    (void) cls;
    jsize rank = (*jni)->GetArrayLength(jni, shape);
    jlong *dims = (*jni)->GetLongArrayElements(jni, shape, NULL);
    if (dims == NULL) return 0;
    int64_t size = 1;
    for (jsize i = 0; i < rank && size >= 0; i++) {
        if (dims[i] < 0 || __builtin_mul_overflow(size, dims[i], &size)) size = -1;
    }
    if (size != (*jni)->GetArrayLength(jni, data)) {
        (*jni)->ReleaseLongArrayElements(jni, shape, dims, JNI_ABORT);
        throw_state(jni, "tensor shape");
        return 0;
    }
    OrtValue *value = NULL;
    OrtStatus *status = FN(CREATE_TENSOR_AS_ORT_VALUE,
        OrtStatus *(*)(OrtAllocator *, const int64_t *, size_t, int, OrtValue **))(
        allocator, (const int64_t *) dims, (size_t) rank, TENSOR_FLOAT, &value);
    (*jni)->ReleaseLongArrayElements(jni, shape, dims, JNI_ABORT);
    if (failed(jni, status)) return 0;
    void *target = NULL;
    if (failed(jni, FN(GET_TENSOR_MUTABLE_DATA, OrtStatus *(*)(OrtValue *, void **))(value, &target))) {
        FN(RELEASE_VALUE, void (*)(OrtValue *))(value);
        return 0;
    }
    (*jni)->GetFloatArrayRegion(jni, data, 0, (jsize) size, (jfloat *) target);
    return (jlong) (intptr_t) value;
}

// Форма тензора. Модель вправе отдать что угодно — по форме Kotlin и решает, как читать числа.
JNIEXPORT jlongArray JNICALL
Java_com_pwnall_note_Ort_shape(JNIEnv *jni, jclass cls, jlong handle) {
    (void) cls;
    size_t rank = 0, count = 0;
    int type = 0;
    int64_t *dims = shape_of(jni, (OrtValue *) (intptr_t) handle, &type, &rank, &count);
    if (dims == NULL) return NULL;
    jlongArray out = rank > INT32_MAX ? NULL : (*jni)->NewLongArray(jni, (jsize) rank);
    if (out != NULL) (*jni)->SetLongArrayRegion(jni, out, 0, (jsize) rank, (const jlong *) dims);
    else if (rank > INT32_MAX) throw_state(jni, "tensor too large");
    free(dims);
    return out;
}

// Все числа float-тензора — карта вероятностей текста на снимке. Не float — отказ, как у [argmax].
JNIEXPORT jfloatArray JNICALL
Java_com_pwnall_note_Ort_floats(JNIEnv *jni, jclass cls, jlong handle) {
    (void) cls;
    OrtValue *value = (OrtValue *) (intptr_t) handle;
    size_t rank = 0, count = 0;
    int type = 0;
    int64_t *dims = shape_of(jni, value, &type, &rank, &count);
    if (dims == NULL) return NULL;
    free(dims);
    if (type != TENSOR_FLOAT) {
        throw_state(jni, "not a float tensor");
        return NULL;
    }
    if (count > INT32_MAX) {
        throw_state(jni, "tensor too large");
        return NULL;
    }
    float *data = NULL;
    if (failed(jni, FN(GET_TENSOR_MUTABLE_DATA, OrtStatus *(*)(OrtValue *, void **))(value, (void **) &data))) {
        return NULL;
    }
    jfloatArray out = (*jni)->NewFloatArray(jni, (jsize) count);
    if (out != NULL) (*jni)->SetFloatArrayRegion(jni, out, 0, (jsize) count, data);
    return out;
}

JNIEXPORT void JNICALL
Java_com_pwnall_note_Ort_release(JNIEnv *jni, jclass cls, jlong value) {
    (void) jni;
    (void) cls;
    if (value != 0) FN(RELEASE_VALUE, void (*)(OrtValue *))((OrtValue *) (intptr_t) value);
}

// Имя из Kotlin — копией в своей памяти: вернуть её можно простым free, не трогая JNI, даже
// когда исключение уже летит. Ссылку на строку отпускаем сразу: имён столько, сколько у модели.
static char *utf(JNIEnv *jni, jobjectArray array, jsize i) {
    jstring name = (jstring) (*jni)->GetObjectArrayElement(jni, array, i);
    char *copy = calloc((size_t) (*jni)->GetStringUTFLength(jni, name) + 1, 1);
    if (copy != NULL) (*jni)->GetStringUTFRegion(jni, name, 0, (*jni)->GetStringLength(jni, name), copy);
    (*jni)->DeleteLocalRef(jni, name);
    return copy;
}

// Прогон сессии. Отдаёт тензоры в порядке [wanted]; освобождать их — забота вызывающего.
JNIEXPORT jlongArray JNICALL
Java_com_pwnall_note_Ort_run(
    JNIEnv *jni, jclass cls, jlong session, jobjectArray in_names, jlongArray in_values, jobjectArray wanted
) {
    (void) cls;
    jsize in_count = (*jni)->GetArrayLength(jni, in_names);
    jsize out_count = (*jni)->GetArrayLength(jni, wanted);
    // Тензор входа берётся по номеру его имени: тензоров меньше, чем имён, — чтение мимо массива.
    if ((*jni)->GetArrayLength(jni, in_values) != in_count) {
        throw_state(jni, "inputs");
        return NULL;
    }
    const char **inputs = calloc((size_t) in_count + 1, sizeof(char *));
    const char **outputs = calloc((size_t) out_count + 1, sizeof(char *));
    OrtValue **results = calloc((size_t) out_count + 1, sizeof(OrtValue *));
    const OrtValue **feeds = calloc((size_t) in_count + 1, sizeof(OrtValue *));
    int ready = inputs != NULL && outputs != NULL && results != NULL && feeds != NULL;
    for (jsize i = 0; ready && i < in_count; i++) {
        jlong feed = 0;
        (*jni)->GetLongArrayRegion(jni, in_values, i, 1, &feed);
        feeds[i] = (const OrtValue *) (intptr_t) feed;
        ready = (inputs[i] = utf(jni, in_names, i)) != NULL;
    }
    for (jsize i = 0; ready && i < out_count; i++) ready = (outputs[i] = utf(jni, wanted, i)) != NULL;
    jlongArray out = NULL;
    if (!ready) {
        throw_state(jni, "out of memory");
    } else if (!failed(jni, FN(RUN,
        OrtStatus *(*)(OrtSession *, const void *, const char *const *, const OrtValue *const *, size_t,
                       const char *const *, size_t, OrtValue **))(
        (OrtSession *) (intptr_t) session, NULL, inputs, feeds, (size_t) in_count,
        outputs, (size_t) out_count, results))) {
        out = (*jni)->NewLongArray(jni, out_count);
        for (jsize i = 0; i < out_count; i++) {
            jlong handle = (jlong) (intptr_t) results[i];
            if (out != NULL) (*jni)->SetLongArrayRegion(jni, out, i, 1, &handle);
            // Массив не выделился — тензоры никому не достанутся, освобождаем здесь.
            else FN(RELEASE_VALUE, void (*)(OrtValue *))(results[i]);
        }
    }
    for (jsize i = 0; inputs != NULL && i < in_count; i++) free((void *) inputs[i]);
    for (jsize i = 0; outputs != NULL && i < out_count; i++) free((void *) outputs[i]);
    free(inputs);
    free(outputs);
    free(results);
    free(feeds);
    return out;
}

// Форма тензора, тип его чисел и сколько их. NULL — не тензор.
static int64_t *shape_of(JNIEnv *jni, OrtValue *value, int *type, size_t *rank, size_t *count) {
    OrtTensorTypeAndShapeInfo *info = NULL;
    if (failed(jni, FN(GET_TENSOR_TYPE_AND_SHAPE,
        OrtStatus *(*)(const OrtValue *, OrtTensorTypeAndShapeInfo **))(value, &info))) return NULL;
    int64_t *dims = NULL;
    OrtStatus *status = FN(GET_TENSOR_ELEMENT_TYPE,
        OrtStatus *(*)(const OrtTensorTypeAndShapeInfo *, int *))(info, type);
    if (status == NULL) {
        status = FN(GET_DIMENSIONS_COUNT, OrtStatus *(*)(const OrtTensorTypeAndShapeInfo *, size_t *))(info, rank);
    }
    if (status == NULL) {
        status = FN(GET_TENSOR_SHAPE_ELEMENT_COUNT,
            OrtStatus *(*)(const OrtTensorTypeAndShapeInfo *, size_t *))(info, count);
    }
    if (!failed(jni, status)) {
        dims = calloc(*rank + 1, sizeof(int64_t));
        if (dims == NULL) {
            throw_state(jni, "out of memory");
        } else if (failed(jni, FN(GET_DIMENSIONS,
            OrtStatus *(*)(const OrtTensorTypeAndShapeInfo *, int64_t *, size_t))(info, dims, *rank))) {
            free(dims);
            dims = NULL;
        }
    }
    FN(RELEASE_TENSOR_TYPE_AND_SHAPE_INFO, void (*)(OrtTensorTypeAndShapeInfo *))(info);
    return dims;
}

// Самое вероятное слово в каждой строке float-тензора [..., словарь]. Сами числа в Kotlin не
// нужны: копировать их туда — мегабайты на каждый шаг ради одного номера.
JNIEXPORT jintArray JNICALL
Java_com_pwnall_note_Ort_argmax(JNIEnv *jni, jclass cls, jlong handle) {
    (void) cls;
    OrtValue *value = (OrtValue *) (intptr_t) handle;
    size_t rank = 0, count = 0;
    int type = 0;
    int64_t *dims = shape_of(jni, value, &type, &rank, &count);
    if (dims == NULL) return NULL;
    size_t width = rank > 0 ? (size_t) dims[rank - 1] : 0;
    free(dims);
    // Числа читаются по четыре байта, а у fp16, int8 или bool они вдвое-вчетверо короче — чтение
    // ушло бы мимо тензора. Тип выхода задаёт модель, а её человек выбирает сам.
    if (type != TENSOR_FLOAT) {
        throw_state(jni, "not a float tensor");
        return NULL;
    }
    if (width == 0) {
        throw_state(jni, "empty tensor");
        return NULL;
    }
    float *data = NULL;
    if (failed(jni, FN(GET_TENSOR_MUTABLE_DATA, OrtStatus *(*)(OrtValue *, void **))(value, (void **) &data))) {
        return NULL;
    }
    size_t rows = count / width;
    // Длина массива и номер слова — jint: больше — обрезанная длина и запись за конец массива.
    if (rows > INT32_MAX || width > INT32_MAX) {
        throw_state(jni, "tensor too large");
        return NULL;
    }
    jintArray out = (*jni)->NewIntArray(jni, (jsize) rows);
    jint *best = out == NULL ? NULL : (*jni)->GetIntArrayElements(jni, out, NULL);
    // NULL — не хватило памяти, и исключение об этом уже летит в Kotlin.
    if (best == NULL) return NULL;
    for (size_t row = 0; row < rows; row++) {
        const float *line = data + row * width;
        size_t top = 0;
        for (size_t i = 1; i < width; i++) if (line[i] > line[top]) top = i;
        best[row] = (jint) top;
    }
    (*jni)->ReleaseIntArrayElements(jni, out, best, 0);
    return out;
}
