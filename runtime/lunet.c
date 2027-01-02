/*
 * C に変換したプログラムの実行時ライブラリです。CTranslator が、生成した C の先頭にこのファイルをそのまま入れます。
 * 意味は VmRuntime.java と Interpreter.java に合わせます。仕様は docs/NATIVE.md です。
 *
 * Everything is static and in one translation unit, so that the compiler can inline and drop what is not used.
 */
#ifndef _WIN32
#define _GNU_SOURCE
#endif
#include <float.h>
#include <math.h>
#include <setjmp.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <shellapi.h>
#include <io.h>
#include <fcntl.h>
#else
#include <dirent.h>
#include <pthread.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <fcntl.h>
#include <signal.h>
#include <unistd.h>
#endif

#define LIKELY(x) __builtin_expect(!!(x), 1)
#define UNLIKELY(x) __builtin_expect(!!(x), 0)
#define COLD __attribute__((noinline, cold))
#define INLINE static inline __attribute__((always_inline))
/* A program with tasks defines LUNET_THREADS first. Then every thread has its own copy of what is marked with LOCAL. */
#ifdef LUNET_THREADS
#define LOCAL _Thread_local
#else
#define LOCAL
#endif

/* ---- values ----
 * A value is an Int in the pointer itself (lowest bit set), or points to an object that begins with a tag.
 * The tags are 64 bits wide so that, by type, a write to an Int or Double element can never change one, and the
 * compiler may keep them in registers during a loop. */

typedef struct Obj { uint64_t tag; } Obj;
typedef Obj *V;

enum { T_INT, T_DOUBLE, T_LONG, T_BOOL, T_STRING, T_NULL, T_UNIT, T_INTS, T_DOUBLES, T_ITEMS, T_RANGE, T_RESULT, T_OBJECT,
    T_CELL, T_BUFFER, T_BUILDER, T_CAUGHT, T_TASK };
/* an object of the program has its type number above the lowest byte */
#define OBJECT_TAG(type) ((uint64_t) T_OBJECT | (uint64_t) (type) << 8)

typedef struct { Obj h; double value; } Double;
/* a 64-bit integer; Ints are tagged pointers, these are boxed */
typedef struct { Obj h; int64_t value; } Long;
static V long_operation(int64_t a, int64_t b, int operator_);
static int64_t long_of(V v);
static V longs_fold(V v, int operation);
typedef struct { int64_t used, capacity; char bytes[]; } Text;
/* UTF-8; points is the number of characters, or -1 until somebody asks */
typedef struct { Obj h; const char *p; int64_t length, points; Text *room; } String;
typedef struct Index Index;
/* What arrays that share their storage know about it. */
typedef struct { int64_t used, capacity, scanned; Index *index; } Shared;
typedef struct { Obj h; int64_t size; void *data; Shared *shared; V owner; } Array;
typedef struct { Obj h; int32_t start, end; } Range;
typedef struct { Obj h; V value; int64_t success; } Result;
typedef struct { Obj h; double d; V r; int32_t i; } Cell;
typedef struct { Obj h; char *p; int64_t length, capacity, units; } Buffer;
typedef struct { Obj h; int64_t size, capacity; void *data; int64_t kind; } Builder;
typedef struct { Obj h; String *message; int64_t place; } Caught;

/* What the program says about one type of its objects. */
enum { K_RECORD, K_CLASS, K_ENUM, K_LAMBDA, K_FUNCTION };
typedef struct {
    const char *name, *fields;
    const int32_t *offsets;
    void *body;
    int32_t kind, tag, arity, count, size;
    /* the same number for all instantiations of a record or an enum entry */
    int32_t identity;
} TypeInfo;
#ifdef LUNET_MACHINE
/* bin/lunet can also run an instruction list (runtime/machine.c), which brings types and places of its own. */
static const TypeInfo HOST_TYPES[];
static const TypeInfo *types_now = HOST_TYPES;
#define TYPES types_now
#else
static const TypeInfo TYPES[];
#endif

static Obj NULL_ = {T_NULL}, UNIT_ = {T_UNIT}, TRUE_ = {T_BOOL}, FALSE_ = {T_BOOL};
#define NOTHING (&NULL_)

INLINE int is_int(V v) { return (int) ((uintptr_t) v & 1); }
INLINE V box(int32_t i) { return (V) (((uintptr_t) (intptr_t) i << 1) | 1); }
INLINE int32_t unbox(V v) { return (int32_t) ((intptr_t) v >> 1); }
INLINE uint64_t tag_of(V v) { return is_int(v) ? T_INT : v->tag; }
INLINE int kind_of(V v) { return is_int(v) ? T_INT : (int) (v->tag & 255); }
INLINE int is_array(V v) { uint64_t t = tag_of(v); return t >= T_INTS && t <= T_ITEMS; }
#define A(v) ((Array *) (v))
#define S(v) ((String *) (v))
#define INTS(a) ((int32_t *) (a)->data)
#define DOUBLES(a) ((double *) (a)->data)
#define ITEMS(a) ((V *) (a)->data)
#define TEXT_CONSTANT(bytes, length, points) {{T_STRING}, bytes, length, points, NULL}

#define MAX_ARRAY 10000000
#define MAX_TEXT 1000000

/* ---- errors ---- */

typedef struct Frame {
    struct Frame *outer;
    jmp_buf state;
    /* how deep the debugger's record of calls was, for machine.c */
    int trace;
} Frame;
#ifdef _WIN32
/* without a frame, longjmp only restores the registers instead of unwinding, which would need tables and time */
#define CATCH(frame) (setjmp((frame)->state) || (((_JUMP_BUFFER *) &(frame)->state)->Frame = 0, 0))
#define RESUME(frame) longjmp((frame)->state, 1)
#else
#define CATCH(frame) _setjmp((frame)->state)
#define RESUME(frame) _longjmp((frame)->state, 1)
#endif

#ifdef LUNET_MACHINE
static const char *const HOST_PLACES[];
static const char *const *places_now = HOST_PLACES;
#define PLACES places_now
/* machine.c: the profile of --profile, and a last look under --debug, when an error ends the program */
static void trace_report(void);
static void trace_failed(void);
#else
static const char *const PLACES[];
#endif
/* where the program is, set before anything outside the generated code that may fail */
static LOCAL int place;
static LOCAL Frame *frames;
static LOCAL V problem;
static LOCAL char *stack_end, *stack_base;

static void *allocate(size_t size, int plain);
static void flush(void);
static String *new_string(const char *bytes, int64_t length, int64_t points);

COLD __attribute__((noreturn)) static void raise_error(V caught) {
    if (frames != NULL) {
        problem = caught;
        RESUME(frames);
    }
    flush();
    Caught *error = (Caught *) caught;
    const char *where = error->place >= 0 ? PLACES[error->place] : "";
    fprintf(stderr, "Lunet: %.*s\n", (int) error->message->length, error->message->p);
    if (*where) fprintf(stderr, "  at %s\n", where);
    fflush(stderr);
#ifdef LUNET_MACHINE
    trace_report();
    trace_failed();
#endif
    _Exit(1);
}
COLD __attribute__((noreturn)) static void fail_text(String *message) {
    Caught *error = allocate(sizeof(Caught), 0);
    *error = (Caught) {{T_CAUGHT}, message, place};
    raise_error(&error->h);
}
COLD __attribute__((noreturn, format(printf, 1, 2))) static void fail(const char *format, ...) {
    char text[512];
    va_list arguments;
    va_start(arguments, format);
    int length = vsnprintf(text, sizeof text, format, arguments);
    va_end(arguments);
    fail_text(new_string(text, length < (int) sizeof text ? length : (int) sizeof text - 1, -1));
}
COLD __attribute__((noreturn)) static void fail_at(int at, const char *message) { place = at; fail("%s", message); }
COLD __attribute__((noreturn)) static void overflow_at(int at) { fail_at(at, "Int overflow"); }
/* the message followed by a text of any length */
COLD __attribute__((noreturn)) static void fail_with(const char *message, String *text) {
    size_t length = strlen(message);
    String *all = new_string(NULL, (int64_t) length + text->length, -1);
    memcpy((char *) all->p, message, length);
    memcpy((char *) all->p + length, text->p, (size_t) text->length);
    fail_text(all);
}

COLD __attribute__((noreturn)) static void too_deep(int at) { fail_at(at, "Evaluation depth limit exceeded"); }
INLINE char *stack_now(void) {
#if defined(__x86_64__) || defined(_M_X64)
    char *now;
    __asm__("movq %%rsp, %0" : "=r"(now));
    return now;
#else
    return (char *) __builtin_frame_address(0);
#endif
}
#define DEEP(at) do { if (UNLIKELY(stack_now() < stack_end)) too_deep(at); } while (0)

/* ---- memory ----
 * A mark and sweep collector. Pointers from the stack are recognized conservatively, and may point inside an object.
 * Objects are at most half a gap apart in size classes; larger ones take whole pages. Nothing is moved. */

#define PAGE_BITS 14
#define PAGE ((size_t) 1 << PAGE_BITS)
#define LARGEST_SMALL 2048
enum { P_FREE, P_SMALL, P_LARGE, P_REST };
typedef struct {
    uint8_t kind, plain, class_;
    /* of a small page: the size of its objects; of a large object: how many pages; of the rest: where it begins */
    uint32_t number;
    /* of a large object: its size; of a small page: 2 to the 32 divided by the size of its objects, rounded up */
    uint64_t bytes;
    /* the next page of the same class that is still to be swept, plus one */
    uint32_t next;
} Page;
typedef struct { uint64_t bits[PAGE / 16 / 64]; } Marks;

static LOCAL char *heap;
static LOCAL Page *pages;
static LOCAL Marks *marks;
static LOCAL size_t page_limit, page_top, page_ready, small_hint, large_hint;
/* With LUNET_STRESS, for tests, memory is collected all the time and whatever is free is overwritten. */
#ifdef LUNET_STRESS
#define LEAST (1u << 16)
#else
#define LEAST (32u << 20)
#endif
static LOCAL uint64_t allocated, threshold = LEAST;

static const uint16_t CLASS_SIZES[] = {16, 32, 48, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 448, 512, 640, 768,
    896, 1024, 1360, 1632, 2048};
#define CLASSES ((int) (sizeof CLASS_SIZES / sizeof *CLASS_SIZES))
static LOCAL char *free_at[2][CLASSES], *free_end[2][CLASSES];
static LOCAL uint32_t sweeping[2][CLASSES], waiting[2][CLASSES];
static LOCAL uint32_t sweep_slot[2][CLASSES];

INLINE int class_of(size_t size) {
    if (size <= 128) return size == 0 ? 0 : (int) ((size - 1) >> 4);
    int class_ = 8;
    while (CLASS_SIZES[class_] < size) class_++;
    return class_;
}

static void *reserve(size_t size) {
#ifdef _WIN32
    return VirtualAlloc(NULL, size, MEM_RESERVE, PAGE_READWRITE);
#else
    void *result = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
    return result == MAP_FAILED ? NULL : result;
#endif
}
static int commit(void *at, size_t size) {
#ifdef _WIN32
    return VirtualAlloc(at, size, MEM_COMMIT, PAGE_READWRITE) != NULL;
#else
    (void) at; (void) size;
    return 1;
#endif
}

#ifdef LUNET_THREADS
static void release(void *at, size_t size) {
#ifdef _WIN32
    (void) size;
    VirtualFree(at, 0, MEM_RELEASE);
#else
    munmap(at, size);
#endif
}
static void decommit(void *at, size_t size) {
#ifdef _WIN32
    VirtualFree(at, size, MEM_DECOMMIT);
#else
    madvise(at, size, MADV_DONTNEED);
#endif
}

#ifdef _WIN32
typedef SRWLOCK Lock;
typedef CONDITION_VARIABLE Signal;
#define UNLOCKED SRWLOCK_INIT
#define NO_SIGNAL CONDITION_VARIABLE_INIT
static void lock(Lock *l) { AcquireSRWLockExclusive(l); }
static void unlock(Lock *l) { ReleaseSRWLockExclusive(l); }
static void wait_signal(Signal *s, Lock *l) { SleepConditionVariableSRW(s, l, INFINITE, 0); }
static void signal_all(Signal *s) { WakeAllConditionVariable(s); }
#else
typedef pthread_mutex_t Lock;
typedef pthread_cond_t Signal;
#define UNLOCKED PTHREAD_MUTEX_INITIALIZER
#define NO_SIGNAL PTHREAD_COND_INITIALIZER
static void lock(Lock *l) { pthread_mutex_lock(l); }
static void unlock(Lock *l) { pthread_mutex_unlock(l); }
static void wait_signal(Signal *s, Lock *l) { pthread_cond_wait(s, l); }
static void signal_all(Signal *s) { pthread_cond_broadcast(s); }
#endif
static Lock output_lock = UNLOCKED, input_lock = UNLOCKED;
#define LOCKED(which, action) do { lock(&which); action; unlock(&which); } while (0)

/* What this thread has already awaited, and whether it should stop. The program itself is never cancelled. */
static int never;
static LOCAL V awaited[32];
static LOCAL int *stop = &never;
static LOCAL int quiet;
#define NO_COLLECTION UINT64_MAX
#else
#define LOCKED(which, action) do { action; } while (0)
#endif

static void start_memory(void) {
    size_t physical;
#ifdef _WIN32
    MEMORYSTATUSEX status = {.dwLength = sizeof status};
    GlobalMemoryStatusEx(&status);
    physical = (size_t) status.ullTotalPhys;
#else
    physical = (size_t) sysconf(_SC_PHYS_PAGES) * (size_t) sysconf(_SC_PAGESIZE);
#endif
    page_limit = (physical / 2) >> PAGE_BITS;
    heap = reserve((page_limit + 1) << PAGE_BITS);
    pages = reserve(page_limit * sizeof(Page));
    marks = reserve(page_limit * sizeof(Marks));
    if (heap == NULL || pages == NULL || marks == NULL) {
        fputs("Lunet: Cannot reserve memory\n", stderr);
        _Exit(1);
    }
    heap = (char *) (((uintptr_t) heap + PAGE - 1) & ~(uintptr_t) (PAGE - 1));
}

/* Makes sure that the pages below `count` can be used. */
static int extend(size_t count) {
    if (count > page_limit) return 0;
    if (count <= page_ready) return 1;
    size_t ready = (count + 255) & ~(size_t) 255;
    if (ready > page_limit) ready = page_limit;
    if (!commit(heap + (page_ready << PAGE_BITS), (ready - page_ready) << PAGE_BITS)
            || !commit(pages + page_ready, (ready - page_ready) * sizeof(Page))
            || !commit(marks + page_ready, (ready - page_ready) * sizeof(Marks))) return 0;
    page_ready = ready;
    return 1;
}

typedef struct { char *at; uint64_t bytes; } Work;
static LOCAL Work *work;
static LOCAL size_t work_count, work_room;
static LOCAL uint64_t live;

static void mark(uintptr_t word) {
    uintptr_t offset = word - (uintptr_t) heap;
    if (offset >= (uintptr_t) page_top << PAGE_BITS) return;
    size_t number = offset >> PAGE_BITS;
    Page *page = &pages[number];
    char *start;
    uint64_t bytes;
    size_t bit;
    if (page->kind == P_SMALL) {
        // a multiplication instead of the division by the size; it is exact below PAGE
        uint32_t size = page->number, slot = (uint32_t) ((offset & (PAGE - 1)) * page->bytes >> 32);
        if ((slot + 1) * size > PAGE) return;
        bytes = size;
        bit = slot * size / 16;
        start = heap + (number << PAGE_BITS) + slot * size;
    } else {
        if (page->kind == P_FREE) return;
        if (page->kind == P_REST) {
            number = page->number;
            page = &pages[number];
        }
        bytes = page->bytes;
        bit = 0;
        start = heap + (number << PAGE_BITS);
    }
    uint64_t *bits = &marks[number].bits[bit >> 6], one = (uint64_t) 1 << (bit & 63);
    if (*bits & one) return;
    *bits |= one;
    live += bytes;
    if (page->plain) return;
    if (work_count == work_room) {
        work_room = work_room ? work_room * 2 : 4096;
        work = realloc(work, work_room * sizeof(Work));
        if (work == NULL) {
            fputs("Lunet: Out of memory\n", stderr);
            _Exit(1);
        }
    }
    // fetched while others are looked at, since most of the time goes into waiting for memory
    __builtin_prefetch(start);
    if (bytes > 64) __builtin_prefetch(start + 64);
    work[work_count++] = (Work) {start, bytes};
}

static void mark_words(const void *from, const void *to) {
    for (const uintptr_t *at = from; (const void *) at < to; at++) mark(*at);
}
static void drain(void) {
    // the last few objects wait here, so that memory has time to deliver them
    enum { WAITING = 8 };
    Work next[WAITING] = {{0}};
    size_t at = 0, empty = 0;
    while (empty < WAITING) {
        Work item = next[at];
        if (work_count > 0) {
            next[at] = work[--work_count];
            __builtin_prefetch(next[at].at);
            empty = 0;
        } else {
            next[at].bytes = 0;
            empty++;
        }
        at = (at + 1) % WAITING;
        if (item.bytes > 0) {
            mark_words(item.at, item.at + item.bytes);
            empty = 0;
        }
    }
}

/* The generated code calls mark_words for its global variables here. */
static void mark_globals(void);

COLD static void collect(void) {
#ifdef LUNET_THREADS
    if (threshold == NO_COLLECTION) { fputs("Lunet: Out of memory\n", stderr); _Exit(1); }
#endif
    jmp_buf registers;
#if defined(__clang__) || defined(__GNUC__)
    __builtin_unwind_init();
#endif
    memset(&registers, 0, sizeof registers);
    setjmp(registers);
    memset(marks, 0, page_top * sizeof(Marks));
    live = 0;
    mark_words(&registers, (char *) &registers + sizeof registers);
    drain();
    mark_words((void *) ((uintptr_t) stack_now() & ~(uintptr_t) 7), stack_base);
    mark((uintptr_t) problem);
    mark_globals();
#ifdef LUNET_THREADS
    mark_words(awaited, awaited + 32);
#endif
    drain();
    memset(free_at, 0, sizeof free_at);
    memset(free_end, 0, sizeof free_end);
    memset(sweeping, 0, sizeof sweeping);
    memset(waiting, 0, sizeof waiting);
    for (size_t i = page_top; i-- > 0;) {
        Page *page = &pages[i];
        if (page->kind == P_SMALL) {
            uint64_t any = 0;
            for (size_t k = 0; k < sizeof marks->bits / 8; k++) any |= marks[i].bits[k];
            if (any == 0) page->kind = P_FREE;
            else {
                page->next = waiting[page->plain][page->class_];
                waiting[page->plain][page->class_] = (uint32_t) i + 1;
            }
        } else if (page->kind == P_LARGE && !(marks[i].bits[0] & 1)) {
            for (size_t k = 0, n = page->number; k < n; k++) page[k].kind = P_FREE;
        }
    }
    small_hint = large_hint = 0;
    allocated = 0;
    // more memory for less marking, as long as there is plenty of it
    uint64_t room = live < (uint64_t) page_limit << PAGE_BITS >> 3 ? live * 2 : live;
    threshold = room > LEAST ? room : LEAST;
#ifdef LUNET_STRESS
    threshold = LEAST;
    for (size_t i = 0; i < page_top; i++) {
        char *start = heap + (i << PAGE_BITS);
        if (pages[i].kind == P_FREE) memset(start, 0xDD, PAGE);
        if (pages[i].kind != P_SMALL) continue;
        for (uint32_t at = 0; at + pages[i].number <= PAGE; at += pages[i].number) {
            if (!(marks[i].bits[at / 16 >> 6] >> (at / 16 & 63) & 1)) memset(start + at, 0xDD, pages[i].number);
        }
    }
#endif
}

static size_t find_pages(size_t count) {
    size_t *hint = count == 1 ? &small_hint : &large_hint, at = *hint, run = 0;
    while (at < page_top) {
        Page *page = &pages[at];
        if (page->kind == P_FREE) {
            at++;
            if (++run == count) {
                *hint = at;
                return at - count;
            }
        } else {
            run = 0;
            at += page->kind == P_LARGE ? page->number : 1;
        }
    }
    // the free pages at the end count as well
    size_t start = page_top - run;
    if (!extend(start + count)) return SIZE_MAX;
    page_top = start + count;
    *hint = page_top;
    return start;
}
static size_t take_pages(size_t count) {
    size_t found = find_pages(count);
    if (found == SIZE_MAX) {
        collect();
        found = find_pages(count);
        if (found == SIZE_MAX) fail("Out of memory");
    }
    memset(&marks[found], 0, sizeof(Marks));
    return found;
}

COLD static void *allocate_large(size_t size, int plain) {
    size_t count = (size + PAGE - 1) >> PAGE_BITS;
    if (allocated + (count << PAGE_BITS) > threshold) collect();
    allocated += count << PAGE_BITS;
    size_t at = take_pages(count);
    pages[at] = (Page) {.kind = P_LARGE, .plain = (uint8_t) plain, .number = (uint32_t) count, .bytes = count << PAGE_BITS};
    for (size_t i = 1; i < count; i++) pages[at + i] = (Page) {.kind = P_REST, .number = (uint32_t) at};
    char *result = heap + (at << PAGE_BITS);
    // what is left over from earlier objects would keep others alive
    if (!plain) memset(result, 0, size);
    return result;
}

COLD static void *allocate_slowly(int class_, int plain) {
    uint32_t size = CLASS_SIZES[class_], slots = (uint32_t) (PAGE / size);
    for (;;) {
        uint32_t number = sweeping[plain][class_];
        if (number != 0) {
            // the next run of objects that nobody uses
            uint64_t *bits = marks[number - 1].bits;
            uint32_t slot = sweep_slot[plain][class_];
#define USED(slot) (bits[(slot) * size / 16 >> 6] >> ((slot) * size / 16 & 63) & 1)
            while (slot < slots && USED(slot)) slot++;
            if (slot < slots) {
                uint32_t end = slot + 1;
                while (end < slots && !USED(end)) end++;
                sweep_slot[plain][class_] = end;
                char *page = heap + ((size_t) (number - 1) << PAGE_BITS), *result = page + slot * size;
                free_at[plain][class_] = result + size;
                free_end[plain][class_] = page + end * size;
                allocated += (end - slot) * size;
                return result;
            }
#undef USED
        }
        if (allocated > threshold) {
            collect();
            continue;
        }
        sweep_slot[plain][class_] = 0;
        if (waiting[plain][class_] != 0) {
            number = waiting[plain][class_];
            waiting[plain][class_] = pages[number - 1].next;
        } else {
            size_t at = take_pages(1);
            pages[at] = (Page) {.kind = P_SMALL, .plain = (uint8_t) plain, .class_ = (uint8_t) class_, .number = size,
                    .bytes = (((uint64_t) 1 << 32) + size - 1) / size};
            number = (uint32_t) at + 1;
        }
        sweeping[plain][class_] = number;
    }
}

/* `plain` objects hold no pointers. The contents are undefined, except that of large ones that are not plain. */
INLINE void *allocate_inline(size_t size, int plain) {
    int class_ = class_of(size);
    char *result = free_at[plain][class_];
    // both are null at first, which nothing may be added to as a pointer
    uintptr_t next = (uintptr_t) result + CLASS_SIZES[class_];
    if (LIKELY(next <= (uintptr_t) free_end[plain][class_])) {
        free_at[plain][class_] = (char *) next;
        return result;
    }
    return allocate_slowly(class_, plain);
}
static void *allocate(size_t size, int plain) {
    return size > LARGEST_SMALL ? allocate_large(size, plain) : allocate_inline(size, plain);
}
/* one byte more, so that a pointer behind the last element still belongs to the array */
static void *storage(int64_t count, size_t size, int plain) { return allocate((size_t) count * size + 8, plain); }

/* ---- text ---- */

static int64_t count_points(const char *p, int64_t length) {
    int64_t count = 0;
    for (int64_t i = 0; i < length; i++) count += (p[i] & 0xC0) != 0x80;
    return count;
}
static int64_t points(String *s) {
    if (s->points < 0) s->points = count_points(s->p, s->length);
    return s->points;
}
/* The length in UTF-16, which is what limits are given in. */
static int64_t units(String *s) {
    int64_t count = points(s);
    if (count != s->length) for (int64_t i = 0; i < s->length; i++) count += (unsigned char) s->p[i] >= 0xF0;
    return count;
}
static String *new_string(const char *bytes, int64_t length, int64_t count) {
    String *s = allocate(sizeof(String) + (size_t) length + 1, 1);
    char *to = (char *) (s + 1);
    if (bytes != NULL) memcpy(to, bytes, (size_t) length);
    to[length] = 0;
    *s = (String) {{T_STRING}, to, length, count, NULL};
    return s;
}
static V text(const char *bytes) { int64_t n = (int64_t) strlen(bytes); return &new_string(bytes, n, -1)->h; }
static String *string(V v) {
    if (tag_of(v) != T_STRING) fail("Expected String");
    return S(v);
}
/* How many bytes the first `count` characters take. */
static int64_t bytes_of(String *s, int64_t count) {
    if (points(s) == s->length) return count;
    int64_t i = 0;
    while (count > 0) {
        i++;
        while (i < s->length && (s->p[i] & 0xC0) == 0x80) i++;
        count--;
    }
    return i;
}
static uint32_t decode(const char *p, int *length) {
    const unsigned char *b = (const unsigned char *) p;
    if (b[0] < 0x80) { *length = 1; return b[0]; }
    if (b[0] < 0xE0) { *length = 2; return (b[0] & 0x1Fu) << 6 | (b[1] & 0x3F); }
    if (b[0] < 0xF0) { *length = 3; return (b[0] & 0x0Fu) << 12 | (b[1] & 0x3Fu) << 6 | (b[2] & 0x3F); }
    *length = 4;
    return (b[0] & 7u) << 18 | (b[1] & 0x3Fu) << 12 | (b[2] & 0x3Fu) << 6 | (b[3] & 0x3F);
}
static int encode(uint32_t c, char *to) {
    if (c < 0x80) { to[0] = (char) c; return 1; }
    if (c < 0x800) { to[0] = (char) (0xC0 | c >> 6); to[1] = (char) (0x80 | (c & 63)); return 2; }
    if (c < 0x10000) {
        to[0] = (char) (0xE0 | c >> 12); to[1] = (char) (0x80 | (c >> 6 & 63)); to[2] = (char) (0x80 | (c & 63));
        return 3;
    }
    to[0] = (char) (0xF0 | c >> 18); to[1] = (char) (0x80 | (c >> 12 & 63));
    to[2] = (char) (0x80 | (c >> 6 & 63)); to[3] = (char) (0x80 | (c & 63));
    return 4;
}

static char ascii_bytes[256];
static String ascii[128];
static void start_text(void) {
    for (int i = 0; i < 128; i++) {
        ascii_bytes[i * 2] = (char) i;
        ascii[i] = (String) {{T_STRING}, &ascii_bytes[i * 2], 1, 1, NULL};
    }
}
static V one_character(const char *p) {
    if ((unsigned char) *p < 128) return &ascii[(unsigned char) *p].h;
    int length;
    decode(p, &length);
    return &new_string(p, length, 1)->h;
}
static V rt_character(V v, int32_t index) {
    String *s = string(v);
    if (index < 0 || index >= points(s)) fail("String index out of bounds: %d", index);
    return one_character(s->p + bytes_of(s, index));
}

/* A long text gets room behind it, which the texts made from it share; only the one that ends where the room is
 * filled to can be continued there. */
static V rt_concat(V left, V right) {
    String *a = string(left), *b = string(right);
    if (b->length == 0) return left;
    int64_t length = a->length + b->length;
    int64_t count = a->points < 0 || b->points < 0 ? -1 : a->points + b->points;
    if (length < 256) {
        String *s = new_string(NULL, length, count);
        memcpy((char *) s->p, a->p, (size_t) a->length);
        memcpy((char *) s->p + a->length, b->p, (size_t) b->length);
        return &s->h;
    }
    Text *room = a->room;
    if (room == NULL || room->used != a->length || room->capacity < length) {
        int64_t capacity = length + length / 2;
        room = allocate(sizeof(Text) + (size_t) capacity, 1);
        room->capacity = capacity;
        memcpy(room->bytes, a->p, (size_t) a->length);
    }
    memcpy(room->bytes + a->length, b->p, (size_t) b->length);
    room->used = length;
    count = points(a) + points(b);
    String *s = allocate(sizeof(String), 0);
    *s = (String) {{T_STRING}, room->bytes, length, count, room};
    return &s->h;
}
static int32_t rt_textLength(V v) { return (int32_t) points(string(v)); }

static int same_text(String *a, String *b) {
    return a == b || (a->length == b->length && memcmp(a->p, b->p, (size_t) a->length) == 0);
}
static int starts(String *s, String *part) { return part->length <= s->length && memcmp(s->p, part->p, (size_t) part->length) == 0; }
static int ends(String *s, String *part) {
    return part->length <= s->length && memcmp(s->p + s->length - part->length, part->p, (size_t) part->length) == 0;
}
static int64_t find_from(String *s, String *part, int64_t from) {
    if (part->length == 0) return from;
    const char *end = s->p + s->length - part->length;
    for (const char *at = s->p + from; at <= end; at++) {
        at = memchr(at, part->p[0], (size_t) (end - at + 1));
        if (at == NULL) return -1;
        if (memcmp(at, part->p, (size_t) part->length) == 0) return at - s->p;
    }
    return -1;
}
static int rt_startsWith(V v, V part) { return starts(string(v), string(part)); }
static int rt_endsWith(V v, V part) { return ends(string(v), string(part)); }
static int rt_containsText(V v, V part) { return find_from(string(v), string(part), 0) >= 0; }

/* As Character.isWhitespace: no-break spaces do not count. */
static int blank(uint32_t c) {
    return (c >= 9 && c <= 13) || (c >= 28 && c <= 32) || c == 0x1680 || (c >= 0x2000 && c <= 0x200A && c != 0x2007)
            || c == 0x2028 || c == 0x2029 || c == 0x205F || c == 0x3000;
}
static String *part_of(String *s, int64_t from, int64_t to) {
    return new_string(s->p + from, to - from, points(s) == s->length ? to - from : -1);
}
static String *strip(String *s) {
    int64_t from = 0, to = s->length;
    int n;
    while (from < to && blank(decode(s->p + from, &n))) from += n;
    while (to > from) {
        int64_t last = to - 1;
        while ((s->p[last] & 0xC0) == 0x80) last--;
        if (!blank(decode(s->p + last, &n))) break;
        to = last;
    }
    return part_of(s, from, to);
}
/* As String.trim: everything up to a space. */
static String *trim(String *s) {
    int64_t from = 0, to = s->length;
    while (from < to && (unsigned char) s->p[from] <= ' ') from++;
    while (to > from && (unsigned char) s->p[to - 1] <= ' ') to--;
    return part_of(s, from, to);
}
static int rt_isBlank(V v) { return strip(string(v))->length == 0; }

/* The order of UTF-16, as compareTo has it: characters outside the first plane come before U+E000. */
static int text_order(String *a, String *b) {
    int64_t n = a->length < b->length ? a->length : b->length, i = 0;
    while (i < n && a->p[i] == b->p[i]) i++;
    if (i == n) return a->length < b->length ? -1 : a->length > b->length;
    unsigned char x = (unsigned char) a->p[i], y = (unsigned char) b->p[i];
    if ((x >= 0xF0) != (y >= 0xF0) && x >= 0xEE && y >= 0xEE) return x >= 0xF0 ? -1 : 1;
    return x < y ? -1 : 1;
}

/* The digits Double.toString gives: as few as tell the number from its neighbours, but at least two. */
/* Writes a number that is not negative with at least the given count of digits. */
static int show_digits(uint64_t value, char *out, int least) {
    static const char pairs[] = "00010203040506070809101112131415161718192021222324252627282930313233343536373839404142434445464748495051525354555657585960616263646566676869707172737475767778798081828384858687888990919293949596979899";
    char room[24];
    int at = sizeof room;
    for (; value >= 100; value /= 100) memcpy(room + (at -= 2), pairs + value % 100 * 2, 2);
    if (value >= 10) memcpy(room + (at -= 2), pairs + value * 2, 2);
    else room[--at] = (char) ('0' + value);
    while ((int) sizeof room - at < least) room[--at] = '0';
    memcpy(out, room + at, sizeof room - (size_t) at);
    return (int) sizeof room - at;
}
static int show_int(int32_t value, char *out) {
    if (value >= 0) return show_digits((uint64_t) value, out, 1);
    *out = '-';
    return 1 + show_digits((uint64_t) -(int64_t) value, out + 1, 1);
}
static int show_double(double value, char *out) {
    char *to = out;
    if (value < 0) { *to++ = '-'; value = -value; }
    if (value == 0) { memcpy(to, "0.0", 4); return (int) (to - out) + 3; }
    if (value < 1e7 && value == (double) (int32_t) value) {
        to += show_int((int32_t) value, to);
        memcpy(to, ".0", 3);
        return (int) (to - out) + 2;
    }
    if (value >= 1e-3 && value < 1e7) {
        // up to 15 digits, a decimal that gives this number is the only one of its length; the powers and so the quotient are exact
        static const double powers[] = {1, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9, 1e10, 1e11, 1e12, 1e13, 1e14, 1e15, 1e16, 1e17};
        for (int places = 1; places <= 17 && value * powers[places] < 1e15; places++) {
            double whole = floor(value * powers[places] + 0.5);
            if (whole / powers[places] != value) continue;
            uint64_t scale = (uint64_t) powers[places], all = (uint64_t) whole;
            to += show_digits(all / scale, to, 1);
            *to++ = '.';
            to += show_digits(all % scale, to, places);
            *to = 0;
            return (int) (to - out);
        }
    }
    char digits[40];
    int exponent = 0;
    for (int precision = value < DBL_MIN ? 1 : 14; precision <= 16; precision++) {
        char shown[40];
        snprintf(shown, sizeof shown, "%.*e", precision, value);
        int good = strtod(shown, NULL) == value;
        int significand;
        if (!good && precision == 15 && frexp(value, &significand) == 0.5) {
            // the neighbour below a power of two is nearer, so the next decimal above may do when the nearest does not
            for (int i = precision + 1; i >= 0; i--) {
                if (shown[i] == '.') continue;
                if (shown[i] != '9') { shown[i]++; break; }
                shown[i] = '0';
            }
            good = strtod(shown, NULL) == value;
        }
        if (!good && precision < 16) continue;
        digits[0] = shown[0];
        memcpy(digits + 1, shown + 2, (size_t) precision);
        digits[precision + 1] = 0;
        exponent = atoi(strchr(shown, 'e') + 1);
        break;
    }
    int count = (int) strlen(digits);
    while (count > 1 && digits[count - 1] == '0') count--;
    if (value >= 1e-3 && value < 1e7) {
        if (exponent < 0) {
            *to++ = '0'; *to++ = '.';
            for (int i = -1; i > exponent; i--) *to++ = '0';
            memcpy(to, digits, (size_t) count);
            to += count;
        } else {
            for (int i = 0; i <= exponent; i++) *to++ = i < count ? digits[i] : '0';
            *to++ = '.';
            if (count <= exponent + 1) *to++ = '0';
            for (int i = exponent + 1; i < count; i++) *to++ = digits[i];
        }
        *to = 0;
        return (int) (to - out);
    }
    *to++ = digits[0]; *to++ = '.';
    if (count == 1) *to++ = '0';
    memcpy(to, digits + 1, (size_t) count - 1);
    to += count - 1;
    return (int) (to - out) + sprintf(to, "E%d", exponent);
}

static V rt_buffer(void) {
    Buffer *b = allocate(sizeof(Buffer), 0);
    *b = (Buffer) {{T_BUFFER}, NULL, 0, 0, 0};
    b->p = allocate(64, 1);
    b->capacity = 64;
    return &b->h;
}
static void put(Buffer *b, const char *bytes, int64_t length) {
    if (b->length + length > b->capacity) {
        int64_t capacity = (b->length + length) * 2;
        char *p = allocate((size_t) capacity, 1);
        memcpy(p, b->p, (size_t) b->length);
        b->p = p;
        b->capacity = capacity;
    }
    memcpy(b->p + b->length, bytes, (size_t) length);
    b->length += length;
    b->units += length;
}
static void puts_(Buffer *b, const char *bytes) { put(b, bytes, (int64_t) strlen(bytes)); }
static void put_string(Buffer *b, String *s) {
    put(b, s->p, s->length);
    b->units += units(s) - s->length;
}
static String *finished(Buffer *b) { return new_string(b->p, b->length, b->units == b->length ? b->length : -1); }

static void put_value(Buffer *b, V v) {
    char number[40];
    DEEP(place);
    switch (kind_of(v)) {
        case T_INT: put(b, number, show_int(unbox(v), number)); break;
        case T_DOUBLE: put(b, number, show_double(((Double *) v)->value, number)); break;
        case T_LONG: put(b, number, snprintf(number, sizeof number, "%lld", (long long) ((Long *) v)->value)); break;
        case T_BOOL: puts_(b, v == &TRUE_ ? "true" : "false"); break;
        case T_STRING: put_string(b, S(v)); break;
        case T_NULL: puts_(b, "null"); break;
        case T_UNIT: puts_(b, "()"); break;
        case T_INTS: case T_DOUBLES: case T_ITEMS: {
            Array *a = A(v);
            puts_(b, "[");
            for (int64_t i = 0; i < a->size; i++) {
                if (i > 0) puts_(b, ", ");
                if (v->tag == T_INTS) put(b, number, show_int(INTS(a)[i], number));
                else if (v->tag == T_DOUBLES) put(b, number, show_double(DOUBLES(a)[i], number));
                else put_value(b, ITEMS(a)[i]);
            }
            puts_(b, "]");
            break;
        }
        case T_RANGE: put(b, number, sprintf(number, "%d..<%d", ((Range *) v)->start, ((Range *) v)->end)); break;
        case T_RESULT:
            puts_(b, ((Result *) v)->success ? "Success(" : "Failure(");
            put_value(b, ((Result *) v)->value);
            puts_(b, ")");
            break;
        case T_OBJECT: {
            const TypeInfo *type = &TYPES[v->tag >> 8];
            if (type->kind == K_CLASS || type->kind == K_LAMBDA) {
                puts_(b, "<"); puts_(b, type->name); puts_(b, type->kind == K_CLASS ? " instance>" : " lambda>");
            } else if (type->kind == K_FUNCTION) puts_(b, "<function>");
            else {
                puts_(b, type->name);
                if (type->kind == K_ENUM && type->count == 0) break;
                puts_(b, "(");
                for (int i = 0; i < type->count; i++) {
                    if (i > 0) puts_(b, ", ");
                    char *field = (char *) v + type->offsets[i];
                    switch (type->fields[i]) {
                        case 'I': put(b, number, show_int(*(int32_t *) field, number)); break;
                        case 'B': puts_(b, *(int32_t *) field ? "true" : "false"); break;
                        case 'D': put(b, number, show_double(*(double *) field, number)); break;
                        default: put_value(b, *(V *) field);
                    }
                }
                puts_(b, ")");
            }
            break;
        }
        case T_TASK: puts_(b, "<task>"); break;
        default: fail("Cannot display value");
    }
}
static V rt_show(V v) {
    if (tag_of(v) == T_STRING) return v;
    Buffer *b = (Buffer *) rt_buffer();
    put_value(b, v);
    return &finished(b)->h;
}
static V rt_showInt(int32_t value) { char out[16]; int length = show_int(value, out); return &new_string(out, length, length)->h; }
static V rt_showBool(int32_t value) { return text(value ? "true" : "false"); }
static V rt_showDouble(double value) { char out[40]; int length = show_double(value, out); return &new_string(out, length, length)->h; }

static void limited(V buffer) { if (((Buffer *) buffer)->units > MAX_TEXT) fail("String template is too long"); }
static void rt_addText(V b, V v) { put_value((Buffer *) b, v); limited(b); }
static void rt_addTextInt(V b, int32_t value) { char out[16]; put((Buffer *) b, out, show_int(value, out)); limited(b); }
static void rt_addTextBool(V b, int32_t value) { puts_((Buffer *) b, value ? "true" : "false"); limited(b); }
static void rt_addTextDouble(V b, double value) { char out[40]; put((Buffer *) b, out, show_double(value, out)); limited(b); }
static V rt_bufferText(V b) { return &finished((Buffer *) b)->h; }

/* ---- boxes and numbers ---- */

static V rt_nothing(void) { return NOTHING; }
static V rt_unit(void) { return &UNIT_; }
INLINE int rt_absent(V v) { return v == NOTHING; }
INLINE V rt_boxInt(int32_t value) { return box(value); }
INLINE V rt_boxBool(int32_t value) { return value ? &TRUE_ : &FALSE_; }
INLINE V new_double(double value) {
    Double *d = allocate_inline(sizeof(Double), 1);
    d->h.tag = T_DOUBLE;
    d->value = value;
    return &d->h;
}
static V rt_boxDouble(double value) {
    if (!(fabs(value) <= DBL_MAX)) fail("Double overflow");
    return new_double(value + 0.0);
}
INLINE int32_t rt_unboxInt(V v) { if (!is_int(v)) fail("Expected Int"); return unbox(v); }
INLINE int rt_unboxBool(V v) { if (v != &TRUE_ && v != &FALSE_) fail("Expected Bool"); return v == &TRUE_; }
INLINE double rt_unboxDouble(V v) { if (tag_of(v) != T_DOUBLE) fail("Expected Double"); return ((Double *) v)->value; }

INLINE int32_t rt_divide(int32_t a, int32_t b) {
    if (UNLIKELY(b == 0)) fail("Division by zero");
    if (UNLIKELY(b == -1)) { if (a == INT32_MIN) fail("Int overflow"); return -a; }
    return a / b;
}
INLINE int32_t rt_remainder(int32_t a, int32_t b) {
    if (UNLIKELY(b == 0)) fail("Remainder by zero");
    return UNLIKELY(b == -1) ? 0 : a % b;
}
INLINE int32_t rt_negate(int32_t value) { if (value == INT32_MIN) fail("Integer overflow"); return -value; }
INLINE int32_t rt_absInt(int32_t value) { if (value == INT32_MIN) fail("Integer overflow in abs"); return value < 0 ? -value : value; }
INLINE int32_t rt_signInt(int32_t value) { return (value > 0) - (value < 0); }
INLINE int32_t rt_maxInt(int32_t a, int32_t b) { return a > b ? a : b; }
INLINE int32_t rt_minInt(int32_t a, int32_t b) { return a < b ? a : b; }
INLINE double rt_finite(double value) { if (UNLIKELY(!(fabs(value) <= DBL_MAX))) fail("Double overflow"); return value + 0.0; }
INLINE double rt_bounded(double value) { if (UNLIKELY(!(fabs(value) <= DBL_MAX))) fail("Double overflow"); return value; }
INLINE double rt_divideDouble(double a, double b) { if (UNLIKELY(b == 0)) fail("Division by zero"); return a / b; }
INLINE double rt_remainderDouble(double a, double b) { if (UNLIKELY(b == 0)) fail("Remainder by zero"); return fmod(a, b); }
INLINE double rt_absDouble(double value) { return fabs(value); }
INLINE double rt_sqrt(double value) { if (UNLIKELY(value < 0)) fail("sqrt requires a non-negative value"); return sqrt(value); }
static double rt_exp(double value) { return rt_finite(exp(value)); }
static double rt_log(double value) { if (value <= 0) fail("log requires a positive value"); return log(value) + 0.0; }
static double rt_sin(double value) { return sin(value) + 0.0; }
static double rt_cos(double value) { return cos(value) + 0.0; }
static double power_of(double base, double exponent) {
    // as in Java, unlike in C: 1 to the power of NaN aside, nothing else differs for finite numbers
    double result = pow(base, exponent);
    if (!(fabs(result) <= DBL_MAX)) fail("Double out of range");
    return result;
}
static double rt_pow(double base, double exponent) { return power_of(base, exponent) + 0.0; }
static int32_t whole_number(double value) {
    if (value < INT32_MIN || value > INT32_MAX) fail("Int overflow");
    return (int32_t) value;
}
INLINE int32_t rt_toInt(double value) { return whole_number(trunc(value)); }
static int32_t rt_floor(double value) { return whole_number(floor(value)); }
static int32_t rt_ceil(double value) { return whole_number(ceil(value)); }
static int32_t rt_round(double value) { return whole_number(floor(value + 0.5)); }

/* ---- variables that lambdas share ---- */

static V rt_cell(void) {
    Cell *cell = allocate_inline(sizeof(Cell), 0);
    *cell = (Cell) {{T_CELL}, 0, NULL, 0};
    return &cell->h;
}
INLINE int32_t rt_cellInt(V cell) { return ((Cell *) cell)->i; }
INLINE double rt_cellDouble(V cell) { return ((Cell *) cell)->d; }
INLINE V rt_cellValue(V cell) { return ((Cell *) cell)->r; }
INLINE void rt_setCellInt(V cell, int32_t value) { ((Cell *) cell)->i = value; }
INLINE void rt_setCellDouble(V cell, double value) { ((Cell *) cell)->d = value; }
INLINE void rt_setCellValue(V cell, V value) { ((Cell *) cell)->r = value; }

/* ---- ranges ---- */

static V rt_range(int32_t start, int32_t end) {
    Range *range = allocate(sizeof(Range), 1);
    *range = (Range) {{T_RANGE}, start, end};
    return &range->h;
}
static Range *range_of(V v) { if (tag_of(v) != T_RANGE) fail("Expected a range"); return (Range *) v; }
static int32_t rt_rangeStart(V v) { return range_of(v)->start; }
static int32_t rt_rangeEnd(V v) { return range_of(v)->end; }
static int32_t rt_rangeSize(int32_t start, int32_t end) {
    int64_t size = (int64_t) end - start;
    if (size > MAX_ARRAY) fail("Array is too long");
    return size < 0 ? 0 : (int32_t) size;
}
INLINE int rt_within(int32_t value, int32_t start, int32_t end) { return value >= start && value < end; }
INLINE int rt_bothTrue(int32_t a, int32_t b) { return (a & b) != 0; }
INLINE int rt_eitherTrue(int32_t a, int32_t b) { return (a | b) != 0; }

/* ---- arrays ---- */

static Array *array_of(uint64_t tag, void *data, int64_t size) {
    Array *a = allocate_inline(sizeof(Array), 0);
    *a = (Array) {{tag}, size, data, NULL, NULL};
    return a;
}
static Array *new_ints(int64_t size) { return array_of(T_INTS, storage(size, 4, 1), size); }
static Array *new_doubles(int64_t size) { return array_of(T_DOUBLES, storage(size, 8, 1), size); }
static Array *new_items(int64_t size) { return array_of(T_ITEMS, storage(size, sizeof(V), 0), size); }
static Array *array(V v) { if (!is_array(v)) fail("Expected Array"); return A(v); }
static size_t width_of(Array *a) { return a->h.tag == T_INTS ? 4 : 8; }

static V element(Array *a, int64_t i) {
    if (a->h.tag == T_INTS) return box(INTS(a)[i]);
    return a->h.tag == T_DOUBLES ? new_double(DOUBLES(a)[i]) : ITEMS(a)[i];
}
/* Ints and Doubles are kept unboxed when all elements are of that kind. */
static Array *unboxed(Array *a) {
    int64_t n = a->size;
    if (a->h.tag != T_ITEMS || n == 0) return a;
    V *items = ITEMS(a);
    uint64_t kind = tag_of(items[0]);
    if (kind != T_INT && kind != T_DOUBLE) return a;
    for (int64_t i = 1; i < n; i++) if (tag_of(items[i]) != kind) return a;
    if (kind == T_INT) {
        Array *out = new_ints(n);
        for (int64_t i = 0; i < n; i++) INTS(out)[i] = unbox(items[i]);
        return out;
    }
    Array *out = new_doubles(n);
    for (int64_t i = 0; i < n; i++) DOUBLES(out)[i] = ((Double *) items[i])->value;
    return out;
}
static Array *boxed_copy(Array *a, int64_t size) {
    Array *out = new_items(size);
    for (int64_t i = 0; i < a->size && i < size; i++) ITEMS(out)[i] = element(a, i);
    return out;
}
static Array *part(Array *a, int64_t from, int64_t to) {
    if (from == 0 && to == a->size) return a;
    size_t width = width_of(a);
    Array *out = array_of(a->h.tag, storage(to - from, width, a->h.tag != T_ITEMS), to - from);
    memcpy(out->data, (char *) a->data + from * (int64_t) width, (size_t) (to - from) * width);
    return unboxed(out);
}
static Array *copy_of(Array *a) {
    size_t width = width_of(a);
    Array *out = array_of(a->h.tag, storage(a->size, width, a->h.tag != T_ITEMS), a->size);
    memcpy(out->data, a->data, (size_t) a->size * width);
    return out;
}

INLINE int32_t rt_length(V v) { return (int32_t) A(v)->size; }

/* Reading an element calls nothing that returns: so the C compiler sees that the array stays the same
 * and looks at its kind, size and place only once before a loop. */
COLD __attribute__((noreturn)) static void no_element(V v, int64_t index, int at) {
    // with 64 bits the sum of a base and an offset cannot overflow, and one that would is never an index
    if (index != (int32_t) index) overflow_at(at);
    place = at;
    if (index >= 0 && index < array(v)->size) fail("Unexpected kind of element");
    fail("Array index out of bounds");
}
#define WITHIN(v, index, kind) (A(v)->h.tag == (kind) && (uint64_t) (index) < (uint64_t) A(v)->size)
INLINE int32_t int_element(V v, int64_t index, int at) {
    if (LIKELY(WITHIN(v, index, T_INTS))) return INTS(A(v))[index];
    if (WITHIN(v, index, T_ITEMS) && is_int(ITEMS(A(v))[index])) return unbox(ITEMS(A(v))[index]);
    no_element(v, index, at);
}
INLINE double double_element(V v, int64_t index, int at) {
    if (LIKELY(WITHIN(v, index, T_DOUBLES))) return DOUBLES(A(v))[index];
    if (WITHIN(v, index, T_ITEMS) && tag_of(ITEMS(A(v))[index]) == T_DOUBLE) return ((Double *) ITEMS(A(v))[index])->value;
    no_element(v, index, at);
}
INLINE int32_t rt_getInt(V v, int32_t index, int at) { return int_element(v, index, at); }
INLINE double rt_getDouble(V v, int32_t index, int at) { return double_element(v, index, at); }
INLINE int32_t rt_getIntAt(V v, int32_t base, int32_t offset, int at) { return int_element(v, (int64_t) base + offset, at); }
INLINE double rt_getDoubleAt(V v, int32_t base, int32_t offset, int at) { return double_element(v, (int64_t) base + offset, at); }
INLINE int32_t rt_product(int32_t a, int32_t b, int at) {
    int32_t result;
    if (UNLIKELY(__builtin_mul_overflow(a, b, &result))) overflow_at(at);
    return result;
}
COLD static V slow_get(V v, int32_t index, int at) {
    place = at;
    Array *a = array(v);
    if (index < 0 || index >= a->size) fail("Array index out of bounds");
    return element(a, index);
}
INLINE V rt_get(V v, int32_t index, int at) {
    if (LIKELY(A(v)->h.tag == T_ITEMS && (uint64_t) (int64_t) index < (uint64_t) A(v)->size)) return ITEMS(A(v))[(int64_t) index];
    return slow_get(v, index, at);
}
INLINE int rt_getBool(V v, int32_t index, int at) {
    if (UNLIKELY(!WITHIN(v, (int64_t) index, T_ITEMS))) no_element(v, index, at);
    V item = ITEMS(A(v))[(int64_t) index];
    if (LIKELY(item == &TRUE_)) return 1;
    if (UNLIKELY(item != &FALSE_)) fail_at(at, "Expected Bool");
    return 0;
}

static Array *target(V v, int32_t index) {
    Array *a = array(v);
    if (index < 0 || index >= a->size) fail("Array index out of bounds: %d", index);
    return a;
}
static void rt_checkIndex(V v, int32_t index) { target(v, index); }
static V rt_own(V v, int32_t owned) { return owned ? v : &copy_of(array(v))->h; }
static V rt_ownRow(V matrix, int32_t index, V mark_) {
    V *rows = ITEMS(array(matrix));
    Array *row = array(rows[index]);
    if (row->owner == mark_) return &row->h;
    row = copy_of(row);
    row->owner = mark_;
    rows[index] = &row->h;
    return &row->h;
}
/* The owner of arrays that only one field sees, and of rows that only such an array holds. */
static Obj FIELD_ = {T_UNIT};
COLD static V claimed(V v) {
    Array *a = copy_of(array(v));
    if (a->h.tag == T_ITEMS) {
        for (int64_t i = 0; i < a->size; i++) {
            V item = ITEMS(a)[i];
            uint64_t kind = tag_of(item);
            if ((kind == T_ITEMS || kind == T_INTS || kind == T_DOUBLES) && A(item)->owner == &FIELD_) A(item)->owner = NULL;
        }
    }
    a->owner = &FIELD_;
    return &a->h;
}
INLINE V rt_claim(V v) {
    Array *a = array(v);
    return LIKELY(a->owner == &FIELD_) ? v : claimed(v);
}
INLINE V rt_claimRow(V matrix, int32_t index) { return rt_ownRow(matrix, index, &FIELD_); }
INLINE V rt_share(V v) {
    uint64_t kind = tag_of(v);
    if ((kind == T_ITEMS || kind == T_INTS || kind == T_DOUBLES) && UNLIKELY(A(v)->owner == &FIELD_)) A(v)->owner = NULL;
    return v;
}
COLD __attribute__((noreturn)) static void no_target(V v, int32_t index, int at) {
    place = at;
    target(v, index);
    fail("Unexpected kind of element");
}
COLD static void slow_set(V v, int32_t index, V value, int at) {
    place = at;
    ITEMS(target(v, index))[index] = value;
}
INLINE void rt_setInt(V v, int32_t index, int32_t value, int at) {
    if (LIKELY(A(v)->h.tag == T_INTS && (uint64_t) (int64_t) index < (uint64_t) A(v)->size)) INTS(A(v))[(int64_t) index] = value;
    else if (WITHIN(v, (int64_t) index, T_ITEMS)) ITEMS(A(v))[(int64_t) index] = box(value);
    else no_target(v, index, at);
}
INLINE void rt_setDouble(V v, int32_t index, double value, int at) {
    if (LIKELY(A(v)->h.tag == T_DOUBLES && (uint64_t) (int64_t) index < (uint64_t) A(v)->size)) DOUBLES(A(v))[(int64_t) index] = value;
    else slow_set(v, index, new_double(value), at);
}

static V rt_update(V v, int32_t index, V value, int32_t owned) {
    Array *a = target(v, index);
    uint64_t kind = tag_of(value);
    if (a->h.tag == T_INTS && kind == T_INT) {
        if (!owned) a = copy_of(a);
        INTS(a)[index] = unbox(value);
        return &a->h;
    }
    if (a->h.tag == T_DOUBLES && kind == T_DOUBLE) {
        if (!owned) a = copy_of(a);
        DOUBLES(a)[index] = ((Double *) value)->value;
        return &a->h;
    }
    if (a->h.tag != T_ITEMS) {
        a = boxed_copy(a, a->size);
        ITEMS(a)[index] = value;
        return &unboxed(a)->h;
    }
    if (!owned) a = copy_of(a);
    ITEMS(a)[index] = value;
    return &a->h;
}
static V rt_updateInt(V v, int32_t index, int32_t value, int32_t owned) { return rt_update(v, index, box(value), owned); }
static V rt_updateDouble(V v, int32_t index, double value, int32_t owned) {
    Array *a = target(v, index);
    if (a->h.tag != T_DOUBLES) return rt_update(v, index, new_double(value), owned);
    if (!owned) a = copy_of(a);
    DOUBLES(a)[index] = value;
    return &a->h;
}

/* Writes into the room behind the array if no other array continues there. */
static V rt_append(V v, V value) {
    Array *a = array(v);
    int64_t n = a->size;
    if (n >= MAX_ARRAY) fail("Array is too long");
    uint64_t kind = tag_of(value);
    if (n == 0 || (a->h.tag == T_INTS && kind != T_INT) || (a->h.tag == T_DOUBLES && kind != T_DOUBLE)) {
        Array *out = boxed_copy(a, n + 1);
        ITEMS(out)[n] = value;
        out = unboxed(out);
        if (a->owner == &FIELD_) out->owner = &FIELD_;
        return &out->h;
    }
    Shared *shared = a->shared;
    void *data = a->data;
    if (shared == NULL || shared->used != n || shared->capacity == n) {
        int64_t capacity = n + (n >> 1) + 8;
        size_t width = width_of(a);
        data = storage(capacity, width, a->h.tag != T_ITEMS);
        memcpy(data, a->data, (size_t) n * width);
        // what is known about these elements stays true for a longer array with the same beginning
        if (shared == NULL || shared->used != n) {
            shared = allocate(sizeof(Shared), 0);
            *shared = (Shared) {0, 0, 0, NULL};
        }
        shared->capacity = capacity;
    }
    if (a->h.tag == T_INTS) ((int32_t *) data)[n] = unbox(value);
    else if (a->h.tag == T_DOUBLES) ((double *) data)[n] = ((Double *) value)->value;
    else ((V *) data)[n] = value;
    shared->used = n + 1;
    Array *out = array_of(a->h.tag, data, n + 1);
    out->shared = shared;
    // the field read the old array only to replace it, or its mark would be gone
    if (a->owner == &FIELD_) out->owner = &FIELD_;
    return &out->h;
}

/* The arrays one after another. */
static Array *joined(Array **parts, int64_t count) {
    int64_t total = 0, at = 0;
    uint64_t kind = 0;
    for (int64_t i = 0; i < count; i++) {
        if (parts[i]->size == 0) continue;
        total += parts[i]->size;
        kind = kind == 0 || kind == parts[i]->h.tag ? parts[i]->h.tag : T_ITEMS;
    }
    if (kind == 0) kind = T_ITEMS;
    size_t width = kind == T_INTS ? 4 : 8;
    Array *out = array_of(kind, storage(total, width, kind != T_ITEMS), total);
    for (int64_t i = 0; i < count; i++) {
        Array *each = parts[i];
        if (each->h.tag == kind) memcpy((char *) out->data + at * (int64_t) width, each->data, (size_t) each->size * width);
        else for (int64_t k = 0; k < each->size; k++) ITEMS(out)[at + k] = element(each, k);
        at += each->size;
    }
    return out;
}
static V rt_join(V left, V right) {
    Array *parts[] = {array(left), array(right)};
    if (parts[0]->size + parts[1]->size > MAX_ARRAY) fail("Array is too long");
    return &joined(parts, 2)->h;
}

static V rt_at(V v, V position) {
    if (tag_of(v) == T_STRING) {
        if (is_int(position)) return rt_character(v, unbox(position));
        if (tag_of(position) != T_RANGE) fail("Expected Int");
    }
    int64_t size = tag_of(v) == T_STRING ? points(S(v)) : array(v)->size;
    if (tag_of(position) == T_RANGE) {
        int32_t from = ((Range *) position)->start, to = ((Range *) position)->end;
        if (from < 0 || from > to || to > size) fail("Range out of bounds: %d..<%d of %d", from, to, (int) size);
        if (tag_of(v) == T_STRING) return &part_of(S(v), bytes_of(S(v), from), bytes_of(S(v), to))->h;
        return &part(A(v), from, to)->h;
    }
    int32_t index = rt_unboxInt(position);
    if (index < 0 || index >= size) fail("Array index out of bounds");
    return element(A(v), index);
}

static V rt_builder(int32_t expected) {
    Builder *b = allocate(sizeof(Builder), 0);
    int64_t capacity = expected < 8 ? 8 : expected > MAX_ARRAY ? MAX_ARRAY : expected;
    *b = (Builder) {{T_BUILDER}, 0, capacity, NULL, 0};
    return &b->h;
}
COLD static void grow_builder(Builder *b, int kind) {
    size_t width = kind == T_INTS ? 4 : 8;
    int64_t capacity = b->capacity;
    if (b->data != NULL) {
        if (b->size >= MAX_ARRAY) fail("Array is too long");
        capacity += (capacity >> 1) + 1;
        if (capacity > MAX_ARRAY) capacity = MAX_ARRAY;
    }
    void *data = storage(capacity, width, kind != T_ITEMS);
    if (b->data != NULL) memcpy(data, b->data, (size_t) b->size * width);
    b->data = data;
    b->capacity = capacity;
    b->kind = kind;
}
#define ADD(type, tag, value) do { Builder *b = (Builder *) builder; \
    if (UNLIKELY(b->data == NULL || b->size == b->capacity)) grow_builder(b, tag); \
    ((type *) b->data)[b->size++] = value; } while (0)
INLINE void rt_addInt(V builder, int32_t value) { ADD(int32_t, T_INTS, value); }
INLINE void rt_addDouble(V builder, double value) { ADD(double, T_DOUBLES, value); }
INLINE void rt_addValue(V builder, V value) { ADD(V, T_ITEMS, value); }
INLINE void rt_addBool(V builder, int32_t value) { ADD(V, T_ITEMS, value ? &TRUE_ : &FALSE_); }
static Array *built(V builder) {
    Builder *b = (Builder *) builder;
    if (b->data == NULL) return new_items(0);
    return unboxed(array_of((uint64_t) b->kind, b->data, b->size));
}
static V rt_built(V builder) { return &built(builder)->h; }

static void check_alike(Array *a, int depth) {
    if (a->h.tag != T_ITEMS || a->size == 0) return;
    if (depth >= 128) fail("Array type nesting limit exceeded");
    V *items = ITEMS(a);
    for (int64_t i = 0; i < a->size; i++) if (items[i] == NOTHING) return;
    int nested = is_array(items[0]);
    for (int64_t i = 0; i < a->size; i++) {
        if (nested ? !is_array(items[i]) : kind_of(items[i]) != kind_of(items[0])) fail("Array elements have different types");
    }
    if (nested) check_alike(joined((Array **) items, a->size), depth + 1);
}
static V rt_builtAlike(V builder) {
    Array *a = built(builder);
    check_alike(a, 0);
    return &a->h;
}

/* ---- comparing ---- */

static V field_of(V object, const TypeInfo *type, int i) {
    char *field = (char *) object + type->offsets[i];
    switch (type->fields[i]) {
        case 'I': return box(*(int32_t *) field);
        case 'B': return rt_boxBool(*(int32_t *) field);
        case 'D': return new_double(*(double *) field);
        default: return *(V *) field;
    }
}
static int equal_slowly(V a, V b);
INLINE int rt_equal(V a, V b) {
    if (a == b) return 1;
    if (is_int(a) || is_int(b)) return 0;
    // two entries of an enum, the most common case by far
    if (a->tag != b->tag && kind_of(a) == T_OBJECT && kind_of(b) == T_OBJECT
            && TYPES[a->tag >> 8].identity != TYPES[b->tag >> 8].identity) return 0;
    return equal_slowly(a, b);
}
static int equal_slowly(V a, V b) {
    if (a->tag == T_STRING && b->tag == T_STRING) return same_text(S(a), S(b));
    if (is_array(a) && is_array(b)) {
        Array *x = A(a), *y = A(b);
        if (x->size != y->size) return 0;
        if (a->tag == T_INTS && b->tag == T_INTS) return memcmp(x->data, y->data, (size_t) x->size * 4) == 0;
        for (int64_t i = 0; i < x->size; i++) if (!rt_equal(element(x, i), element(y, i))) return 0;
        return 1;
    }
    if (a->tag != b->tag && (kind_of(a) != T_OBJECT || kind_of(b) != T_OBJECT
            || TYPES[a->tag >> 8].identity != TYPES[b->tag >> 8].identity)) return 0;
    switch (kind_of(a)) {
        case T_DOUBLE: return ((Double *) a)->value == ((Double *) b)->value;
        case T_LONG: return ((Long *) a)->value == ((Long *) b)->value;
        case T_RANGE: return ((Range *) a)->start == ((Range *) b)->start && ((Range *) a)->end == ((Range *) b)->end;
        case T_RESULT: return ((Result *) a)->success == ((Result *) b)->success
                && rt_equal(((Result *) a)->value, ((Result *) b)->value);
        case T_OBJECT: {
            const TypeInfo *type = &TYPES[a->tag >> 8];
            if (type->kind >= K_LAMBDA) fail("Comparison does not support this kind of value");
            if (a == b) return 1;
            if (type->kind == K_CLASS) return 0;
            DEEP(place);
            for (int i = 0; i < type->count; i++) {
                char *x = (char *) a + type->offsets[i], *y = (char *) b + type->offsets[i];
                char kind = type->fields[i];
                if (kind == 'R' ? !rt_equal(*(V *) x, *(V *) y) : kind == 'D' ? *(double *) x != *(double *) y
                        : *(int32_t *) x != *(int32_t *) y) return 0;
            }
            return 1;
        }
        default: return a == b;
    }
}
static int order(V a, V b, const char *message) {
    if (is_int(a) && is_int(b)) return (unbox(a) > unbox(b)) - (unbox(a) < unbox(b));
    uint64_t kind = tag_of(a);
    if (kind == T_DOUBLE && tag_of(b) == T_DOUBLE) {
        double x = ((Double *) a)->value, y = ((Double *) b)->value;
        return (x > y) - (x < y);
    }
    if (kind == T_LONG && tag_of(b) == T_LONG) {
        int64_t x = ((Long *) a)->value, y = ((Long *) b)->value;
        return (x > y) - (x < y);
    }
    if (kind != T_STRING || tag_of(b) != T_STRING) fail("%s", message);
    return text_order(S(a), S(b));
}
static int32_t rt_order(V a, V b) { return order(a, b, "Expected String"); }

/* An index of the first positions of values, for arrays that are searched often and only grow at their end. */
struct Index { int64_t covered, room; int32_t *slots; uint32_t *hashes; };

static int indexable(V v) {
    int kind = kind_of(v);
    if (kind == T_OBJECT) {
        const TypeInfo *type = &TYPES[v->tag >> 8];
        if (type->kind != K_RECORD && type->kind != K_ENUM) return 0;
        for (int i = 0; i < type->count; i++) {
            if (type->fields[i] == 'R' && !indexable(*(V *) ((char *) v + type->offsets[i]))) return 0;
        }
        return 1;
    }
    return kind == T_INT || kind == T_DOUBLE || kind == T_LONG || kind == T_STRING || kind == T_BOOL;
}
static uint64_t mix(uint64_t h) { h *= 0x9E3779B97F4A7C15u; return h ^ h >> 32; }
static uint64_t hash(V v) {
    uint64_t h = 0;
    switch (kind_of(v)) {
        case T_INT: return mix((uint64_t) (uint32_t) unbox(v));
        case T_DOUBLE: memcpy(&h, &((Double *) v)->value, 8); return mix(h);
        case T_LONG: return mix((uint64_t) ((Long *) v)->value + 3);
        case T_BOOL: return v == &TRUE_ ? 1 : 2;
        case T_STRING: {
            String *s = S(v);
            int64_t i = 0;
            h = (uint64_t) s->length;
            for (; i + 8 <= s->length; i += 8) { uint64_t word; memcpy(&word, s->p + i, 8); h = mix(h ^ word); }
            uint64_t rest = 0;
            memcpy(&rest, s->p + i, (size_t) (s->length - i));
            return mix(h ^ rest);
        }
        case T_OBJECT: {
            const TypeInfo *type = &TYPES[v->tag >> 8];
            if (type->kind != K_RECORD && type->kind != K_ENUM) return 0;
            h = OBJECT_TAG(type->identity);
            for (int i = 0; i < type->count; i++) h = mix(h) + hash(field_of(v, type, i));
            return mix(h);
        }
        default: return 0;
    }
}
static void enter_index(Index *index, uint32_t h, int32_t position) {
    int64_t mask = index->room - 1, slot = h & mask;
    while (index->slots[slot] != 0) slot = (slot + 1) & mask;
    index->slots[slot] = position + 1;
    index->hashes[slot] = h;
}
static void enlarge(Index *index) {
    int64_t old = index->room;
    int32_t *slots = index->slots;
    uint32_t *hashes = index->hashes;
    int64_t room = old * 2;
    int32_t *more = storage(room, 4, 1);
    memset(more, 0, (size_t) room * 4);
    uint32_t *more_hashes = storage(room, 4, 1);
    index->room = room;
    index->slots = more;
    index->hashes = more_hashes;
    // in the order of their positions, so that the first of several equal values is found first
    int32_t *order_ = storage(index->covered + 1, 4, 1);
    uint32_t *of = storage(index->covered + 1, 4, 1);
    for (int64_t i = 0; i < old; i++) if (slots[i] != 0) { order_[slots[i] - 1] = 1; of[slots[i] - 1] = hashes[i]; }
    for (int64_t i = 0; i < index->covered; i++) enter_index(index, of[i], (int32_t) i);
}
static int64_t position_of(Array *a, V wanted) {
    int64_t n = a->size;
    if (n > 8 && indexable(wanted)) {
        Shared *shared = a->shared;
        if (shared == NULL) {
            shared = allocate(sizeof(Shared), 0);
            *shared = (Shared) {n, n, 0, NULL};
            a->shared = shared;
        }
        if (shared->index != NULL || shared->scanned > 4 * n + 64) {
            Index *index = shared->index;
            if (index == NULL) {
                index = allocate(sizeof(Index), 0);
                *index = (Index) {0, 64, NULL, NULL};
                index->slots = storage(64, 4, 1);
                memset(index->slots, 0, 64 * 4);
                index->hashes = storage(64, 4, 1);
                shared->index = index;
            }
            for (; index->covered < n; index->covered++) {
                if (index->covered * 2 >= index->room) enlarge(index);
                uint64_t h = a->h.tag == T_INTS ? mix((uint64_t) (uint32_t) INTS(a)[index->covered]) : hash(element(a, index->covered));
                enter_index(index, (uint32_t) h, (int32_t) index->covered);
            }
            uint32_t h = (uint32_t) hash(wanted);
            int64_t mask = index->room - 1;
            for (int64_t slot = h & mask; index->slots[slot] != 0; slot = (slot + 1) & mask) {
                int64_t at = index->slots[slot] - 1;
                // positions behind this array belong to a longer one that shares the storage
                if (index->hashes[slot] == h && at < n && rt_equal(element(a, at), wanted)) return at;
            }
            return -1;
        }
        shared->scanned += n;
    }
    if (a->h.tag == T_INTS) {
        if (is_int(wanted)) for (int64_t i = 0, x = unbox(wanted); i < n; i++) if (INTS(a)[i] == x) return i;
        return -1;
    }
    if (a->h.tag == T_DOUBLES) {
        if (tag_of(wanted) == T_DOUBLE) for (int64_t i = 0; i < n; i++) if (DOUBLES(a)[i] == ((Double *) wanted)->value) return i;
        return -1;
    }
    for (int64_t i = 0; i < n; i++) if (rt_equal(ITEMS(a)[i], wanted)) return i;
    return -1;
}
static int scalar(V v) { int kind = kind_of(v); return kind <= T_STRING; }
static int rt_contains(V item, V container) {
    if (tag_of(container) == T_RANGE) {
        int32_t number = rt_unboxInt(item);
        return number >= ((Range *) container)->start && number < ((Range *) container)->end;
    }
    Array *a = array(container);
    if (a->size == 0) return 0;
    V first = element(a, 0);
    if (scalar(item) && scalar(first) && kind_of(item) != kind_of(first)) fail("Membership type mismatch");
    return position_of(a, item) >= 0;
}
static int32_t rt_position(V container, V item) { return (int32_t) position_of(array(container), item); }

/* ---- array arithmetic ---- */

enum { O_ADD, O_SUB, O_MUL, O_DIV, O_REM, O_EQ, O_NE, O_LT, O_LE, O_GT, O_GE, O_AND, O_OR, O_POW };

static int32_t rt_powInt(int32_t base, int32_t exponent) {
    if (exponent < 0) fail("** on Ints needs an exponent of 0 or more");
    // these never leave the range, however large the exponent is
    if (base == 0 || base == 1) return exponent == 0 ? 1 : base;
    if (base == -1) return exponent % 2 == 0 ? 1 : -1;
    int32_t result = 1;
    for (int32_t i = 0; i < exponent; i++) if (__builtin_mul_overflow(result, base, &result)) fail("Int overflow");
    return result;
}
static int32_t int_operation(int32_t a, int32_t b, int operator_) {
    int32_t result;
    int wrong;
    switch (operator_) {
        case O_ADD: wrong = __builtin_add_overflow(a, b, &result); break;
        case O_SUB: wrong = __builtin_sub_overflow(a, b, &result); break;
        case O_MUL: wrong = __builtin_mul_overflow(a, b, &result); break;
        case O_DIV: return rt_divide(a, b);
        default: return rt_remainder(a, b);
    }
    if (wrong) fail("Int overflow");
    return result;
}
static double double_operation(double a, double b, int operator_) {
    switch (operator_) {
        case O_ADD: return a + b;
        case O_SUB: return a - b;
        case O_MUL: return a * b;
        case O_DIV: return rt_divideDouble(a, b);
        default: return rt_remainderDouble(a, b);
    }
}
INLINE int holds(int operator_, int less, int same) {
    switch (operator_) {
        case O_EQ: return same;
        case O_NE: return !same;
        case O_LT: return less;
        case O_LE: return less || same;
        case O_GT: return !less && !same;
        default: return !less;
    }
}
static V scalar_operation(V a, V b, int operator_) {
    if (operator_ == O_AND) { int x = rt_unboxBool(a), y = rt_unboxBool(b); return rt_boxBool(x & y); }
    if (operator_ == O_OR) { int x = rt_unboxBool(a), y = rt_unboxBool(b); return rt_boxBool(x | y); }
    if (operator_ == O_EQ || operator_ == O_NE) return rt_boxBool((operator_ == O_EQ) == rt_equal(a, b));
    if (operator_ == O_POW) return tag_of(a) == T_DOUBLE ? rt_boxDouble(rt_pow(((Double *) a)->value, rt_unboxDouble(b)))
            : box(rt_powInt(rt_unboxInt(a), rt_unboxInt(b)));
    if (tag_of(a) == T_DOUBLE) {
        double x = ((Double *) a)->value, y = rt_unboxDouble(b);
        if (operator_ >= O_LT) return rt_boxBool(holds(operator_, x < y, x == y));
        return rt_boxDouble(double_operation(x, y, operator_));
    }
    if (tag_of(a) == T_LONG || tag_of(b) == T_LONG) {
        int64_t x = long_of(a), y = long_of(b);
        if (operator_ >= O_LT) return rt_boxBool(holds(operator_, x < y, x == y));
        return long_operation(x, y, operator_);
    }
    int32_t x = rt_unboxInt(a), y = rt_unboxInt(b);
    if (operator_ >= O_LT) return rt_boxBool(holds(operator_, x < y, x == y));
    return box(int_operation(x, y, operator_));
}

/* Each result depends only on the operands at the same place, which may be where it is written. */
#define EACH _Pragma("clang loop vectorize(assume_safety) interleave(enable)") for (int64_t i = 0; i < count; i++)
#define DOUBLE_LOOP(x, y, op) EACH { double r = x op y + 0.0; out[i] = r; bad |= !(fabs(r) <= DBL_MAX); }
#define DOUBLE_CASES(x, y) switch (operator_) { \
    case O_ADD: DOUBLE_LOOP(x, y, +) break; case O_SUB: DOUBLE_LOOP(x, y, -) break; \
    case O_MUL: DOUBLE_LOOP(x, y, *) break; default: DOUBLE_LOOP(x, y, /) break; }
static int64_t double_piece(double *out, const double *a, int step_a, const double *b, int step_b, int64_t count, int operator_) {
    int64_t bad = 0;
    double first = a[0], second = b[0];
    if (!step_a) DOUBLE_CASES(first, b[i])
    else if (!step_b) DOUBLE_CASES(a[i], second)
    else DOUBLE_CASES(a[i], b[i])
    return bad;
}
#define INT_CASES(x, y) switch (operator_) { \
    case O_ADD: EACH { int32_t p = x, q = y, r = (int32_t) ((uint32_t) p + (uint32_t) q); out[i] = r; bad |= (p ^ r) & (q ^ r); } break; \
    case O_SUB: EACH { int32_t p = x, q = y, r = (int32_t) ((uint32_t) p - (uint32_t) q); out[i] = r; bad |= (p ^ q) & (p ^ r); } break; \
    default: EACH { int64_t r = (int64_t) x * y; out[i] = (int32_t) r; bad |= -(int32_t) ((int32_t) r != r); } }
static int32_t int_piece(int32_t *out, const int32_t *a, int step_a, const int32_t *b, int step_b, int64_t count, int operator_) {
    int32_t bad = 0, first = a[0], second = b[0];
    if (operator_ >= O_DIV) {
        for (int64_t i = 0; i < count; i++) {
            out[i] = operator_ == O_DIV ? rt_divide(step_a ? a[i] : first, step_b ? b[i] : second)
                    : rt_remainder(step_a ? a[i] : first, step_b ? b[i] : second);
        }
    } else if (!step_a) INT_CASES(first, b[i])
    else if (!step_b) INT_CASES(a[i], second)
    else INT_CASES(a[i], b[i])
    return bad;
}

/* Operands of one dimension with unboxed numbers of the same kind; NULL if they are anything else. */
static Array *vectors(V left, V right, int operator_, Array *room) {
    double da, db;
    int32_t ia, ib;
    const void *a, *b;
    int64_t size_a = 1, size_b = 1;
    uint64_t kind, tag = tag_of(left), other = tag_of(right);
    if (tag == T_INT) { ia = unbox(left); a = &ia; kind = T_INTS; }
    else if (tag == T_DOUBLE) { da = ((Double *) left)->value; a = &da; kind = T_DOUBLES; }
    else if (tag == T_INTS || tag == T_DOUBLES) { a = A(left)->data; size_a = A(left)->size; kind = tag; }
    else return NULL;
    if (other == T_INT && kind == T_INTS) { ib = unbox(right); b = &ib; }
    else if (other == T_DOUBLE && kind == T_DOUBLES) { db = ((Double *) right)->value; b = &db; }
    else if (other == kind) { b = A(right)->data; size_b = A(right)->size; }
    else return NULL;
    if (operator_ == O_AND || operator_ == O_OR) return NULL;
    int64_t n = size_a == size_b || size_b == 1 ? size_a : size_b;
    if (size_a != size_b && size_a != 1 && size_b != 1) fail("Array lengths differ: %d and %d", (int) size_a, (int) size_b);
    int step_a = size_a != 1, step_b = size_b != 1;
    if (operator_ == O_POW && kind == T_INTS) {
        Array *out = new_ints(n);
        for (int64_t i = 0; i < n; i++) INTS(out)[i] = rt_powInt(((const int32_t *) a)[i * step_a], ((const int32_t *) b)[i * step_b]);
        return out;
    }
    if (operator_ == O_POW) {
        Array *out = new_doubles(n);
        for (int64_t i = 0; i < n; i++) DOUBLES(out)[i] = rt_pow(((const double *) a)[i * step_a], ((const double *) b)[i * step_b]);
        return out;
    }
    if (operator_ >= O_EQ) {
        Array *out = new_items(n);
        V *to = ITEMS(out);
        if (kind == T_INTS) for (int64_t i = 0; i < n; i++) {
            int32_t x = ((const int32_t *) a)[i * step_a], y = ((const int32_t *) b)[i * step_b];
            to[i] = holds(operator_, x < y, x == y) ? &TRUE_ : &FALSE_;
        } else for (int64_t i = 0; i < n; i++) {
            double x = ((const double *) a)[i * step_a], y = ((const double *) b)[i * step_b];
            to[i] = holds(operator_, x < y, x == y) ? &TRUE_ : &FALSE_;
        }
        return out;
    }
    Array *out = room != NULL && room->h.tag == kind && room->size == n ? room : NULL;
    if (kind == T_INTS) {
        if (out == NULL) out = new_ints(n);
        // a single number is read before anything is written, so it may be in the array that is reused
        if (int_piece(INTS(out), a, step_a, b, step_b, n, operator_) < 0) fail("Int overflow");
        return out;
    }
    // divisors are needed again to explain an error
    if (out == NULL || operator_ == O_REM || (operator_ == O_DIV && &out->h == right)) out = new_doubles(n);
    const double *x = a, *y = b;
    if (operator_ == O_REM) {
        for (int64_t i = 0; i < n; i++) DOUBLES(out)[i] = rt_remainderDouble(x[i * step_a], y[i * step_b]) + 0.0;
        return out;
    }
    if (double_piece(DOUBLES(out), x, step_a, y, step_b, n, operator_)) {
        if (operator_ == O_DIV) for (int64_t i = 0; i < size_b; i++) if (y[i] == 0) fail("Division by zero");
        fail("Double overflow");
    }
    return out;
}

/* How deeply arrays are nested; an empty array counts as one level. */
static int rank_of(V v) {
    int rank = 0;
    while (is_array(v)) {
        rank++;
        if (v->tag != T_ITEMS || A(v)->size == 0) break;
        v = ITEMS(A(v))[0];
    }
    return rank;
}
/* Combines arrays as NumPy does, matching dimensions from the innermost one. */
static V broadcast(V left, int rank_a, V right, int rank_b, int operator_, Array *room) {
    if (rank_a == 0 && rank_b == 0) return scalar_operation(left, right, operator_);
    if (rank_a <= 1 && rank_b <= 1) {
        Array *fast = vectors(left, right, operator_, room);
        if (fast != NULL) return &fast->h;
    }
    Array *a = rank_a >= rank_b ? array(left) : NULL, *b = rank_b >= rank_a ? array(right) : NULL;
    int64_t size = a == NULL ? b->size : b == NULL || b->size == 1 ? a->size : b->size;
    if (a != NULL && b != NULL && a->size != b->size && a->size != 1 && b->size != 1) {
        fail("Array lengths differ: %d and %d", (int) a->size, (int) b->size);
    }
    Array *out = new_items(size);
    for (int64_t i = 0; i < size; i++) {
        V x = a == NULL ? left : element(a, a->size == 1 ? 0 : i), y = b == NULL ? right : element(b, b->size == 1 ? 0 : i);
        ITEMS(out)[i] = broadcast(x, a == NULL ? rank_a : rank_a - 1, y, b == NULL ? rank_b : rank_b - 1, operator_, NULL);
    }
    return &unboxed(out)->h;
}
static V long_operation(int64_t a, int64_t b, int operator_);
static V rt_elementwise(V left, V right, int32_t operator_) {
    if (tag_of(left) == T_LONG && tag_of(right) == T_LONG) return long_operation(((Long *) left)->value, ((Long *) right)->value, operator_);
    return broadcast(left, rank_of(left), right, rank_of(right), operator_, NULL);
}
/* The same for operands of which some are results that nothing else uses: bit 0 for the left one, bit 1 for the other. */
static V rt_elementwiseReusing(V left, V right, int32_t operator_, int32_t free_) {
    if (tag_of(left) == T_LONG && tag_of(right) == T_LONG) return long_operation(((Long *) left)->value, ((Long *) right)->value, operator_);
    Array *room = (free_ & 1) && is_array(left) ? A(left) : (free_ & 2) && is_array(right) ? A(right) : NULL;
    return broadcast(left, rank_of(left), right, rank_of(right), operator_, room);
}
/* ---- Long ---- */
static V new_long(int64_t value) {
    Long *result = allocate(sizeof(Long), 1);
    result->h.tag = T_LONG;
    result->value = value;
    return &result->h;
}
static int64_t long_of(V v) {
    if (UNLIKELY(tag_of(v) != T_LONG)) fail("Expected Long");
    return ((Long *) v)->value;
}
static V long_operation(int64_t a, int64_t b, int operator_) {
    int64_t result;
    int wrong;
    switch (operator_) {
        case O_ADD: wrong = __builtin_add_overflow(a, b, &result); break;
        case O_SUB: wrong = __builtin_sub_overflow(a, b, &result); break;
        case O_MUL: wrong = __builtin_mul_overflow(a, b, &result); break;
        case O_DIV:
            if (b == 0) fail("Division by zero");
            if (a == INT64_MIN && b == -1) fail("Long overflow");
            return new_long(a / b);
        case O_REM:
            if (b == 0) fail("Remainder by zero");
            if (b == -1) return new_long(0);
            return new_long(a % b);
        default: fail("This operator is not for Long");
    }
    if (wrong) fail("Long overflow");
    return new_long(result);
}
/* Reads a decimal Long; 0 when the text is not one. */
static int read_long(String *s, int64_t *value) {
    int64_t i = s->length > 0 && (s->p[0] == '-' || s->p[0] == '+');
    int negative = s->length > 0 && s->p[0] == '-', good = i < s->length;
    uint64_t total = 0;
    for (; good && i < s->length; i++) {
        good = s->p[i] >= '0' && s->p[i] <= '9';
        if (good && total > (UINT64_MAX - 9) / 10) good = 0;
        if (good) total = total * 10 + (uint64_t) (s->p[i] - '0');
    }
    if (!good || total > (uint64_t) INT64_MAX + (negative ? 1 : 0)) return 0;
    *value = negative ? (int64_t) (0 - total) : (int64_t) total;
    return 1;
}
/* The value of a literal, which the compiler checked. */
static V rt_longOf(V text) {
    int64_t value;
    if (!read_long(S(text), &value)) fail_with("Not a Long: ", S(text));
    return new_long(value);
}
static int32_t rt_longToInt(V v) {
    int64_t value = long_of(v);
    if (value != (int32_t) value) fail("Long does not fit into Int: %lld", (long long) value);
    return (int32_t) value;
}
static double rt_longToDouble(V v) { return (double) long_of(v); }
static V rt_longAbs(V v) {
    int64_t value = long_of(v);
    if (value == INT64_MIN) fail("Long overflow");
    return new_long(value < 0 ? -value : value);
}
static int32_t rt_longSign(V v) { int64_t value = long_of(v); return (value > 0) - (value < 0); }
static V rt_intToLong(int32_t value) { return new_long(value); }
static V rt_doubleToLong(double value) {
    if (!(value > -9223372036854775809.0 && value < 9223372036854775808.0)) fail("Double does not fit into Long");
    return new_long((int64_t) value);
}
static V site_toLong(V v) {
    int64_t value;
    if (!read_long(string(v), &value)) fail_with("Not a Long: ", S(v));
    return new_long(value);
}
static V site_toLongOrNull(V v) {
    int64_t value;
    return read_long(string(v), &value) ? new_long(value) : &NULL_;
}

static V rt_combine(V left, V right, int32_t operator_) {
    if (operator_ == O_ADD && tag_of(left) == T_STRING) return rt_concat(left, right);
    if (tag_of(left) == T_LONG && tag_of(right) == T_LONG) return long_operation(((Long *) left)->value, ((Long *) right)->value, operator_);
    return rt_elementwise(left, right, operator_);
}

static Array *filled(V v, const char *operation) {
    Array *a = array(v);
    if (a->size == 0) fail("Cannot reduce empty array with %s", operation);
    return a;
}
static int32_t ints_sum(Array *a) {
    // no sum of so few Ints leaves 64 bits, but every sum on the way has to fit into 32
    int64_t total = 0;
    int bad = 0;
    for (int64_t i = 0; i < a->size; i++) { total += INTS(a)[i]; bad |= total != (int32_t) total; }
    if (bad) fail("Int overflow");
    return (int32_t) total;
}
static int32_t rt_intsSum(V v) {
    Array *a = array(v);
    return a->size == 0 ? 0 : ints_sum(a);
}
#define EXTREME(name, tag, get, type, test) static type name(V v) { \
    Array *a = filled(v, #test[0] == '<' ? "min" : "max"); type best = get(a)[0]; \
    for (int64_t i = 1; i < a->size; i++) { type x = get(a)[i]; best = x test best ? x : best; } return best; }
EXTREME(rt_intsMin, T_INTS, INTS, int32_t, <)
EXTREME(rt_intsMax, T_INTS, INTS, int32_t, >)
EXTREME(rt_doublesMin, T_DOUBLES, DOUBLES, double, <)
EXTREME(rt_doublesMax, T_DOUBLES, DOUBLES, double, >)
static double rt_doublesSum(V v) {
    Array *a = array(v);
    double total = 0;
    for (int64_t i = 0; i < a->size; i++) total += DOUBLES(a)[i];
    return rt_finite(total);
}

/* ---- Result ---- */

static V result(int success, V value) {
    Result *r = allocate_inline(sizeof(Result), 0);
    r->h.tag = T_RESULT;
    r->value = value;
    r->success = success;
    return &r->h;
}
static V rt_success(V value) { return result(1, value); }
static V rt_failure(V value) { return result(0, value); }
static Result *result_of(V v) { if (tag_of(v) != T_RESULT) fail("Expected a Result"); return (Result *) v; }
static int rt_succeeded(V v) { return (int) result_of(v)->success; }
static V rt_payload(V v) { return result_of(v)->value; }

/* ---- function values ---- */

INLINE void *body_of(V function, int count, int at) {
    if (UNLIKELY(kind_of(function) != T_OBJECT)) fail_at(at, "Expected function value");
    const TypeInfo *type = &TYPES[function->tag >> 8];
    if (UNLIKELY(type->body == NULL || type->arity != count)) fail_at(at, "Function value argument count mismatch");
    return type->body;
}
static V call1(V function, V a) {
    int at = place;
    V answer = ((V (*)(V, V)) body_of(function, 1, at))(function, a);
    place = at;
    return answer;
}

/* ---- operations with a site of their own ---- */

static V site_negate(V v) {
    if (is_int(v)) return box(int_operation(0, unbox(v), O_SUB));
    if (tag_of(v) == T_DOUBLE) return rt_boxDouble(-((Double *) v)->value);
    if (tag_of(v) == T_LONG) return long_operation(0, ((Long *) v)->value, O_SUB);
    Array *a = is_array(v) ? A(v) : NULL;
    if (a == NULL) fail("Expected Int");
    if (v->tag == T_DOUBLES) {
        Array *out = new_doubles(a->size);
        for (int64_t i = 0; i < a->size; i++) DOUBLES(out)[i] = -DOUBLES(a)[i] + 0.0;
        return &out->h;
    }
    Array *out = new_items(a->size);
    for (int64_t i = 0; i < a->size; i++) ITEMS(out)[i] = site_negate(element(a, i));
    return &unboxed(out)->h;
}
static V site_not(V v) {
    if (!is_array(v)) return rt_boxBool(!rt_unboxBool(v));
    Array *a = A(v), *out = new_items(a->size);
    for (int64_t i = 0; i < a->size; i++) ITEMS(out)[i] = site_not(element(a, i));
    return &out->h;
}

enum { N_abs, N_sqrt, N_exp, N_log, N_sin, N_cos, N_toInt, N_floor, N_ceil, N_round, N_toDouble };
static double number_result(double x, int operation) {
    switch (operation) {
        case N_abs: return fabs(x);
        case N_sqrt: return rt_sqrt(x);
        case N_exp: return exp(x);
        case N_log: return rt_log(x);
        case N_sin: return sin(x);
        default: return cos(x);
    }
}
static V site_number(V v, int operation) {
    if (is_array(v)) {
        Array *a = A(v);
        if (v->tag == T_INTS && operation == N_toDouble) {
            Array *out = new_doubles(a->size);
            for (int64_t i = 0; i < a->size; i++) DOUBLES(out)[i] = INTS(a)[i];
            return &out->h;
        }
        if (v->tag == T_DOUBLES && operation <= N_cos) {
            Array *out = new_doubles(a->size);
            int bad = 0;
            for (int64_t i = 0; i < a->size; i++) {
                double r = number_result(DOUBLES(a)[i], operation) + 0.0;
                DOUBLES(out)[i] = r;
                bad |= !(fabs(r) <= DBL_MAX);
            }
            if (bad) fail("Double overflow");
            return &out->h;
        }
        Array *out = new_items(a->size);
        for (int64_t i = 0; i < a->size; i++) ITEMS(out)[i] = site_number(element(a, i), operation);
        return &unboxed(out)->h;
    }
    if (tag_of(v) == T_LONG) {
        if (operation == N_toDouble) return new_double((double) ((Long *) v)->value);
        if (operation == N_abs) return rt_longAbs(v);
        fail("This operation is not for Long");
    }
    if (operation == N_toDouble) return new_double(rt_unboxInt(v));
    if (operation == N_abs && is_int(v)) return box(rt_absInt(unbox(v)));
    double x = rt_unboxDouble(v);
    switch (operation) {
        case N_toInt: return box(rt_toInt(x));
        case N_floor: return box(rt_floor(x));
        case N_ceil: return box(rt_ceil(x));
        case N_round: return box(rt_round(x));
        default: return rt_boxDouble(number_result(x, operation));
    }
}

/* The elements in row order; `depth` is the number of array levels the static type says there are. */
static void collect_parts(Array *a, int depth, Builder *parts, int64_t *size) {
    if (depth <= 1) {
        rt_addValue(&parts->h, &a->h);
        *size += a->size;
    } else for (int64_t i = 0; i < a->size; i++) collect_parts(array(element(a, i)), depth - 1, parts, size);
    if (*size > MAX_ARRAY) fail("Array is too long");
}
static Array *flattened(V v, int depth) {
    if (depth <= 1) return array(v);
    Builder *parts = (Builder *) rt_builder(8);
    int64_t size = 0;
    collect_parts(array(v), depth, parts, &size);
    return joined((Array **) parts->data, parts->size);
}
static V site_flatten(V v, int rank) { return &flattened(v, rank)->h; }

/* ---- arrays with any number of dimensions, which are arrays of arrays whose lengths have to agree ---- */

static void verify_shape(Array *a, const int64_t *shape, int rank) {
    if (a->size != shape[0]) fail("Array shapes differ");
    if (rank > 1) for (int64_t i = 0; i < a->size; i++) verify_shape(array(element(a, i)), shape + 1, rank - 1);
}
/* How long the arrays are at every level; levels below an empty one count as empty. */
static void shape_of(Array *a, int64_t *shape, int rank) {
    Array *at = a;
    for (int i = 0; i < rank; i++) {
        shape[i] = at == NULL ? 0 : at->size;
        at = i + 1 == rank || shape[i] == 0 ? NULL : array(element(at, 0));
    }
    verify_shape(a, shape, rank);
}
/* The elements in the order that they have when the axes change places. */
static Array *permuted(Array *flat, const int64_t *shape, const int *order, int rank) {
    int64_t total = flat->size, strides[rank], counts[rank], size = 1, from = 0;
    if (total == 0) return flat;
    for (int i = rank - 1; i >= 0; i--) {
        strides[i] = size;
        size *= shape[i];
        counts[i] = 0;
    }
    uint64_t kind = flat->h.tag;
    Array *out = kind == T_INTS ? new_ints(total) : kind == T_DOUBLES ? new_doubles(total) : new_items(total);
    int64_t inner = shape[order[rank - 1]], step = strides[order[rank - 1]];
    for (int64_t to = 0; to < total; to += inner) {
        if (kind == T_INTS) for (int64_t i = 0; i < inner; i++) INTS(out)[to + i] = INTS(flat)[from + i * step];
        else if (kind == T_DOUBLES) for (int64_t i = 0; i < inner; i++) DOUBLES(out)[to + i] = DOUBLES(flat)[from + i * step];
        else for (int64_t i = 0; i < inner; i++) ITEMS(out)[to + i] = ITEMS(flat)[from + i * step];
        for (int i = rank - 2; i >= 0; i--) {
            from += strides[order[i]];
            if (++counts[i] < shape[order[i]]) break;
            from -= strides[order[i]] * shape[order[i]];
            counts[i] = 0;
        }
    }
    return out;
}
static V nested_part(Array *flat, const int64_t *shape, int levels, int64_t from) {
    if (levels == 1) return &part(flat, from, from + shape[0])->h;
    int64_t size = 1;
    for (int i = 1; i < levels; i++) size *= shape[i];
    Array *out = new_items(shape[0]);
    for (int64_t i = 0; i < shape[0]; i++) ITEMS(out)[i] = nested_part(flat, shape + 1, levels - 1, from + i * size);
    return &out->h;
}
static int32_t number_at(Array *a, int64_t i) { return rt_unboxInt(element(a, i)); }
/* One of the sizes may be -1, which stands for what is left. */
static V site_reshape(V v, V sizes, int rank) {
    Array *a = flattened(v, rank), *given = array(sizes);
    int n = (int) given->size, open = -1, good = 1;
    int64_t shape[n], known = 1;
    for (int i = 0; i < n; i++) {
        shape[i] = number_at(given, i);
        if (shape[i] == -1 && open < 0) open = i;
        else if (shape[i] < 0) good = 0;
        else if (good) good = (known *= shape[i]) <= MAX_ARRAY;
    }
    if (good && open >= 0) {
        good = known > 0 && a->size % known == 0;
        if (good) known *= shape[open] = a->size / known;
    }
    if (!good || known != a->size) {
        Buffer *text = (Buffer *) rt_buffer();
        for (int i = 0; i < n; i++) {
            char digits[32];
            int length = snprintf(digits, sizeof digits, i == 0 ? "%d" : " x %d", number_at(given, i));
            put(text, digits, length);
        }
        put(text, "", 1);
        fail("Cannot reshape %d elements to %s", (int) a->size, text->p);
    }
    return nested_part(a, shape, n, 0);
}
static void read_axes(V given, int *axes, int count, int rank) {
    for (int i = 0; i < count; i++) {
        axes[i] = is_array(given) ? number_at(A(given), i) : rt_unboxInt(given);
        if (axes[i] < 0 || axes[i] >= rank) {
            if (rank == 2) fail("Axis must be 0 or 1, not %d", axes[i]);
            fail("Axis must be 0 to %d, not %d", rank - 1, axes[i]);
        }
        for (int k = 0; k < i; k++) if (axes[k] == axes[i]) fail("Axis %d is given twice", axes[i]);
    }
}
static V site_permute(V v, V given) {
    int rank = (int) array(given)->size, order[rank];
    int64_t shape[rank], ordered[rank];
    shape_of(array(v), shape, rank);
    read_axes(given, order, rank, rank);
    for (int i = 0; i < rank; i++) ordered[i] = shape[order[i]];
    return nested_part(permuted(flattened(v, rank), shape, order, rank), ordered, rank, 0);
}

/* a[.., 0]: three numbers for every axis, which are 0 for all of it, 1 for one place, 2 for a ..< b or 3 for a .. b, then a and b */
static int64_t chosen_from(Array *axes, int64_t i, int64_t size, int64_t *end) {
    int32_t kind = number_at(axes, i);
    int64_t from = kind == 0 ? 0 : number_at(axes, i + 1);
    if (kind == 1) {
        if (from < 0 || from >= size) fail("Array index out of bounds: %d", (int) from);
        *end = from + 1;
        return from;
    }
    *end = kind == 0 ? size : (int64_t) number_at(axes, i + 2) + (kind == 3);
    if (from < 0 || from > *end || *end > size) fail("slice out of range: %lld to %lld", (long long) from, (long long) *end);
    return from;
}
static V chosen_axes(V v, Array *axes, int64_t i) {
    Array *a = array(v);
    int64_t to, from = chosen_from(axes, i, a->size, &to);
    int last = i + 3 == axes->size;
    if (number_at(axes, i) == 1) return last ? element(a, from) : chosen_axes(element(a, from), axes, i + 3);
    if (last) return &part(a, from, to)->h;
    Array *out = new_items(to - from);
    for (int64_t k = from; k < to; k++) ITEMS(out)[k - from] = chosen_axes(element(a, k), axes, i + 3);
    return &unboxed(out)->h;
}
static V site_axes(V v, V axes) { return chosen_axes(v, array(axes), 0); }
static V put_each(V v, V index, int rank, V one, Array *many, int64_t *at);
/* `value` is for every chosen element, or an array with the shape of what is chosen. */
static V put_axes(V v, Array *axes, int64_t i, V value, int single) {
    Array *a = array(v);
    int64_t to, from = chosen_from(axes, i, a->size, &to);
    int whole = number_at(axes, i) == 1;
    Array *many = single || whole ? NULL : array(value);
    if (many != NULL && many->size != to - from) fail("Array lengths differ: %d and %d", (int) (to - from), (int) many->size);
    if (from == to) return v;
    if (i + 3 == axes->size) {
        Array *places = new_ints(to - from);
        for (int64_t k = from; k < to; k++) INTS(places)[k - from] = (int32_t) k;
        int64_t count = 0;
        return put_each(v, &places->h, 1, value, many, &count);
    }
    Array *out = copy_of(a);
    for (int64_t k = from; k < to; k++) ITEMS(out)[k] = put_axes(ITEMS(a)[k], axes, i + 3, many == NULL ? value : element(many, k - from), single);
    return &out->h;
}
static V site_putAxes(V axes, V value, V v, int single) { return put_axes(v, array(axes), 0, value, single); }

/* Sorts keys by their bytes from the lowest; every pass keeps the order of the one before. Answers where the result is. */
#define SORT_KEYS(name, K) \
static K *name(K *keys, int64_t n) { \
    if (n <= 64) { \
        for (int64_t i = 1; i < n; i++) { \
            K key = keys[i]; \
            int64_t k = i; \
            for (; k > 0 && keys[k - 1] > key; k--) keys[k] = keys[k - 1]; \
            keys[k] = key; \
        } \
        return keys; \
    } \
    K *other = storage(n, sizeof(K), 1); \
    int64_t counts[sizeof(K)][256] = {0}; \
    for (int64_t i = 0; i < n; i++) for (unsigned b = 0; b < sizeof(K); b++) counts[b][keys[i] >> b * 8 & 255]++; \
    for (unsigned b = 0; b < sizeof(K); b++) { \
        int64_t *to = counts[b], at = 0; \
        if (to[keys[0] >> b * 8 & 255] == n) continue; \
        for (int i = 0; i < 256; i++) { int64_t count = to[i]; to[i] = at; at += count; } \
        for (int64_t i = 0; i < n; i++) other[to[keys[i] >> b * 8 & 255]++] = keys[i]; \
        K *swap = keys; \
        keys = other; \
        other = swap; \
    } \
    return keys; \
}
SORT_KEYS(sort_long_keys, uint64_t)
SORT_KEYS(sort_int_keys, uint32_t)
#define SIGN ((uint64_t) 1 << 63)
static Array *sorted_doubles(Array *a) {
    int64_t n = a->size;
    Array *out = new_doubles(n);
    if (n == 0) return out;
    uint64_t *keys = storage(n, 8, 1);
    memcpy(keys, a->data, (size_t) n * 8);
    for (int64_t i = 0; i < n; i++) keys[i] ^= keys[i] & SIGN ? ~(uint64_t) 0 : SIGN;
    keys = sort_long_keys(keys, n);
    for (int64_t i = 0; i < n; i++) keys[i] ^= keys[i] & SIGN ? SIGN : ~(uint64_t) 0;
    memcpy(out->data, keys, (size_t) n * 8);
    return out;
}
/* Sorts items by the keys at the same places; equal ones keep their order. */
static void merge_sort(V *keys, V *items, V *key_room, V *room, int64_t n) {
    static const char *const message = "sorted requires matching element types";
    if (n <= 8) {
        for (int64_t i = 1; i < n; i++) {
            V key = keys[i], item = items[i];
            int64_t k = i;
            for (; k > 0 && order(keys[k - 1], key, message) > 0; k--) { keys[k] = keys[k - 1]; items[k] = items[k - 1]; }
            keys[k] = key;
            items[k] = item;
        }
        return;
    }
    int64_t half = n / 2, i = 0, k = half, to = 0;
    merge_sort(keys, items, key_room, room, half);
    merge_sort(keys + half, items + half, key_room, room, n - half);
    if (order(keys[half - 1], keys[half], message) <= 0) return;
    memcpy(key_room, keys, (size_t) half * sizeof(V));
    memcpy(room, items, (size_t) half * sizeof(V));
    while (i < half) {
        if (k < n && order(key_room[i], keys[k], message) > 0) { keys[to] = keys[k]; items[to++] = items[k++]; }
        else { keys[to] = key_room[i]; items[to++] = room[i++]; }
    }
}
static Array *sorted_by(Array *a, Array *keys) {
    int64_t n = a->size;
    Array *items = boxed_copy(a, n);
    keys = boxed_copy(keys, n);
    Array *room = new_items(n), *key_room = new_items(n);
    merge_sort(ITEMS(keys), ITEMS(items), ITEMS(key_room), ITEMS(room), n);
    return unboxed(items);
}
static V site_sorted(V v) {
    Array *a = array(v);
    if (v->tag == T_DOUBLES) return &sorted_doubles(a)->h;
    if (v->tag == T_INTS) {
        int64_t n = a->size;
        if (n == 0) return v;
        uint32_t *keys = storage(n, 4, 1);
        for (int64_t i = 0; i < n; i++) keys[i] = (uint32_t) INTS(a)[i] ^ 0x80000000u;
        keys = sort_int_keys(keys, n);
        for (int64_t i = 0; i < n; i++) keys[i] ^= 0x80000000u;
        Array *out = array_of(T_INTS, keys, n);
        return &out->h;
    }
    for (int64_t i = 0; i < a->size; i++) {
        int kind = kind_of(ITEMS(a)[i]);
        if (kind != T_INT && kind != T_DOUBLE && kind != T_LONG && kind != T_STRING) fail("sorted requires numbers or Strings");
    }
    return &sorted_by(a, a)->h;
}
static V site_sortedBy(V v, V function) {
    Array *a = array(v);
    if (kind_of(function) != T_OBJECT) fail("Expected function value");
    Array *keys = new_items(a->size);
    for (int64_t i = 0; i < a->size; i++) ITEMS(keys)[i] = call1(function, element(a, i));
    return &sorted_by(a, keys)->h;
}

enum { G_sum, G_mean, G_min, G_max, G_variance, G_std, G_median, G_product, G_argmax, G_argmin, G_cumsum };
static const char *const AGGREGATES[] = {"sum", "mean", "min", "max", "variance", "std", "median", "product", "argmax", "argmin", "cumsum"};
static double statistic(Array *a, int operation) {
    int64_t n = a->size;
    if (operation == G_median) {
        double *sorted = DOUBLES(sorted_doubles(a));
        return n % 2 == 1 ? sorted[n / 2] : sorted[n / 2 - 1] / 2 + sorted[n / 2] / 2;
    }
    double total = 0, squares = 0;
    for (int64_t i = 0; i < n; i++) total += DOUBLES(a)[i];
    double mean = total / (double) n;
    if (operation == G_mean) return mean;
    for (int64_t i = 0; i < n; i++) squares += (DOUBLES(a)[i] - mean) * (DOUBLES(a)[i] - mean);
    double variance = squares / (double) n;
    return operation == G_std ? sqrt(variance) : variance;
}
static V site_product(V v, int doubles);
static V site_argmax(V v);
static V site_argmin(V v);
static int longs(Array *a);
static V aggregate(Array *a, int operation, int doubles) {
    if (operation == G_product) return site_product(&a->h, doubles);
    if (a->size == 0) {
        if (operation != G_sum) fail("%s of an empty array", AGGREGATES[operation]);
        return doubles ? new_double(0) : box(0);
    }
    if (operation == G_argmax) return site_argmax(&a->h);
    if (operation == G_argmin) return site_argmin(&a->h);
    if (longs(a) && operation <= G_max) return longs_fold(&a->h, operation);
    if (a->h.tag == T_INTS) {
        if (operation == G_sum) return box(ints_sum(a));
        if (operation == G_min) return box(rt_intsMin(&a->h));
        if (operation == G_max) return box(rt_intsMax(&a->h));
        a = A(site_number(&a->h, N_toDouble));
    }
    if (a->h.tag != T_DOUBLES) fail(doubles ? "Expected Double" : "Expected Int");
    if (operation == G_sum) {
        double total = DOUBLES(a)[0];
        for (int64_t i = 1; i < a->size; i++) total += DOUBLES(a)[i];
        return rt_boxDouble(total);
    }
    if (operation == G_min) return new_double(rt_doublesMin(&a->h));
    if (operation == G_max) return new_double(rt_doublesMax(&a->h));
    return rt_boxDouble(statistic(a, operation));
}

/* How long the rows of a matrix are, which has to be the same for all. */
static int64_t matrix_width(Array *rows) {
    int64_t width = rows->size == 0 ? 0 : array(element(rows, 0))->size;
    for (int64_t i = 0; i < rows->size; i++) if (array(element(rows, i))->size != width) fail("Array shapes differ");
    return width;
}
static Array *column_of(Array *rows, int64_t column) {
    int64_t n = rows->size;
    uint64_t kind = 0;
    for (int64_t i = 0; i < n; i++) {
        Array *row = array(element(rows, i));
        if (column < 0 || column >= row->size) fail("Array index out of bounds: %d", (int) column);
        kind = kind == 0 || kind == row->h.tag ? row->h.tag : T_ITEMS;
    }
    if (kind == T_INTS || kind == T_DOUBLES) {
        Array *out = kind == T_INTS ? new_ints(n) : new_doubles(n);
        for (int64_t i = 0; i < n; i++) {
            if (kind == T_INTS) INTS(out)[i] = INTS(A(ITEMS(rows)[i]))[column];
            else DOUBLES(out)[i] = DOUBLES(A(ITEMS(rows)[i]))[column];
        }
        return out;
    }
    Array *out = new_items(n);
    for (int64_t i = 0; i < n; i++) ITEMS(out)[i] = element(A(ITEMS(rows)[i]), column);
    return unboxed(out);
}
static V site_column(V v, V column) { return &column_of(array(v), rt_unboxInt(column))->h; }
static V site_transpose(V v) {
    Array *rows = array(v);
    int64_t width = matrix_width(rows);
    Array *out = new_items(width);
    for (int64_t i = 0; i < width; i++) ITEMS(out)[i] = &column_of(rows, i)->h;
    return &out->h;
}
static V site_cumsum(V v);
/* The running sums along one axis: it becomes the last one, and goes back to its place afterwards. */
static V cumulated(V v, int axis, int rank) {
    int order[rank], back[rank], at = 0;
    int64_t shape[rank], ordered[rank];
    shape_of(array(v), shape, rank);
    for (int i = 0; i < rank; i++) if (i != axis) order[at++] = i;
    order[at] = axis;
    for (int i = 0; i < rank; i++) {
        ordered[i] = shape[order[i]];
        back[order[i]] = i;
    }
    Array *flat = flattened(v, rank);
    int64_t total = flat->size, size = shape[axis];
    if (total == 0) return v;
    flat = permuted(flat, shape, order, rank);
    int ints = flat->h.tag == T_INTS;
    Array *out = ints ? new_ints(total) : new_doubles(total);
    for (int64_t i = 0; i < total; i += size) {
        Array *sums = A(site_cumsum(&part(flat, i, i + size)->h));
        if (ints) memcpy(INTS(out) + i, INTS(sums), (size_t) size * sizeof(int32_t));
        else memcpy(DOUBLES(out) + i, DOUBLES(sums), (size_t) size * sizeof(double));
    }
    return nested_part(permuted(out, ordered, back, rank), shape, rank, 0);
}
static V site_aggregate(V v, V axis, int operation, int doubles, int rank) {
    if (axis == NULL) return aggregate(flattened(v, rank), operation, doubles);
    int taken = is_array(axis) ? (int) A(axis)->size : 1, axes[taken];
    read_axes(axis, axes, taken, rank);
    if (operation == G_cumsum) return cumulated(v, axes[0], rank);
    if (rank != 2 || taken != 1) {
        // the axes that are left, and then the others, both from the outermost
        int left = rank - taken, order[rank], at = 0;
        int64_t shape[rank], ordered[rank], count = 1, size = 1;
        shape_of(array(v), shape, rank);
        for (int last = 0; last < 2; last++) for (int i = 0; i < rank; i++) {
            int is = 0;
            for (int k = 0; k < taken; k++) is |= axes[k] == i;
            if (is == last) order[at++] = i;
        }
        for (int i = 0; i < rank; i++) {
            ordered[i] = shape[order[i]];
            if (i < left) count *= ordered[i]; else size *= ordered[i];
        }
        Array *flat = permuted(flattened(v, rank), shape, order, rank), *out = new_items(count);
        for (int64_t i = 0; i < count; i++) ITEMS(out)[i] = aggregate(part(flat, i * size, (i + 1) * size), operation, doubles);
        return left == 0 ? ITEMS(out)[0] : nested_part(unboxed(out), ordered, left, 0);
    }
    int32_t direction = axes[0];
    Array *rows = array(v);
    int64_t width = matrix_width(rows), n = direction == 1 ? rows->size : width;
    Array *out = new_items(n);
    for (int64_t i = 0; i < n; i++) ITEMS(out)[i] = aggregate(direction == 1 ? A(ITEMS(rows)[i]) : column_of(rows, i), operation, doubles);
    return &unboxed(out)->h;
}
static V site_select(V v, V mask, int rank) {
    Array *values = flattened(v, rank), *wanted = flattened(mask, rank);
    if (values->size != wanted->size) fail("Array lengths differ: %d and %d", (int) values->size, (int) wanted->size);
    int64_t count = 0, at = 0;
    for (int64_t i = 0; i < wanted->size; i++) count += rt_unboxBool(ITEMS(wanted)[i]);
    size_t width = width_of(values);
    Array *out = array_of(values->h.tag, storage(count, width, values->h.tag != T_ITEMS), count);
    for (int64_t i = 0; i < wanted->size; i++) {
        if (ITEMS(wanted)[i] != &TRUE_) continue;
        if (width == 4) INTS(out)[at++] = INTS(values)[i];
        else ITEMS(out)[at++] = ITEMS(values)[i];
    }
    return &(count == 0 ? new_items(0) : unboxed(out))->h;
}
static V site_pick(V v, V index) {
    Array *a = array(v), *wanted = array(index);
    int64_t n = wanted->size;
    Array *out = n == 0 ? new_items(0) : v->tag == T_INTS ? new_ints(n) : v->tag == T_DOUBLES ? new_doubles(n) : new_items(n);
    for (int64_t i = 0; i < n; i++) {
        int32_t at = wanted->h.tag == T_INTS ? INTS(wanted)[i] : rt_unboxInt(ITEMS(wanted)[i]);
        if (at < 0 || at >= a->size) fail("Array index out of bounds: %d", at);
        if (v->tag == T_INTS) INTS(out)[i] = INTS(a)[at];
        else if (v->tag == T_DOUBLES) DOUBLES(out)[i] = DOUBLES(a)[at];
        else ITEMS(out)[i] = ITEMS(a)[at];
    }
    return &unboxed(out)->h;
}
/* One value for every chosen place, or the next of many; `at` counts them, also those that are missing. */
static V put_each(V v, V index, int rank, V one, Array *many, int64_t *at) {
    Array *a = array(v), *chosen = array(index);
    int64_t n = a->size;
    if (chosen->size == 0) return v;
    int listed = chosen->h.tag == T_INTS;
    if (!listed && n != chosen->size) fail("Array lengths differ: %d and %d", (int) n, (int) chosen->size);
    if (rank > 1) {
        Array *out = new_items(n);
        for (int64_t i = 0; i < n; i++) ITEMS(out)[i] = put_each(ITEMS(a)[i], ITEMS(chosen)[i], rank - 1, one, many, at);
        return &out->h;
    }
    uint64_t given = many != NULL ? many->h.tag : tag_of(one) == T_INT ? T_INTS : tag_of(one) == T_DOUBLE ? T_DOUBLES : T_ITEMS;
    Array *out = given == a->h.tag ? copy_of(a) : a->h.tag == T_ITEMS ? copy_of(a) : boxed_copy(a, n);
    uint64_t kind = out->h.tag;
    int32_t whole = many == NULL && kind == T_INTS ? unbox(one) : 0;
    double number = many == NULL && kind == T_DOUBLES ? ((Double *) one)->value : 0;
    for (int64_t i = 0; i < chosen->size; i++) {
        int64_t to = i;
        if (listed) {
            to = INTS(chosen)[i];
            if (to < 0 || to >= n) fail("Array index out of bounds: %d", (int) to);
        } else if (ITEMS(chosen)[i] != &TRUE_) continue;
        int64_t from = (*at)++;
        if (many != NULL && from >= many->size) continue;
        if (kind == T_INTS) INTS(out)[to] = many == NULL ? whole : INTS(many)[from];
        else if (kind == T_DOUBLES) DOUBLES(out)[to] = many == NULL ? number : DOUBLES(many)[from];
        else ITEMS(out)[to] = many == NULL ? one : element(many, from);
    }
    return &unboxed(out)->h;
}
static V site_put(V index, V value, V v, int rank, int single) {
    int64_t at = 0;
    Array *many = single ? NULL : array(value);
    V result = put_each(v, index, rank, value, many, &at);
    if (many != NULL && at != many->size) fail("Array lengths differ: %d and %d", (int) at, (int) many->size);
    return result;
}
static V site_slice(V v, V start, V end) {
    Array *a = array(v);
    int32_t from = rt_unboxInt(start), to = rt_unboxInt(end);
    if (from < 0 || from > to || to > a->size) fail("slice out of range: %d to %d", from, to);
    return &part(a, from, to)->h;
}
static V site_reverse(V v) {
    Array *a = array(v), *out = copy_of(a);
    int64_t n = a->size;
    if (v->tag == T_INTS) for (int64_t i = 0; i < n; i++) INTS(out)[i] = INTS(a)[n - 1 - i];
    else if (v->tag == T_DOUBLES) for (int64_t i = 0; i < n; i++) DOUBLES(out)[i] = DOUBLES(a)[n - 1 - i];
    else for (int64_t i = 0; i < n; i++) ITEMS(out)[i] = ITEMS(a)[n - 1 - i];
    return &out->h;
}
static V site_distinct(V v) {
    Array *a = array(v);
    V out = &new_items(0)->h;
    for (int64_t i = 0; i < a->size; i++) {
        V each = element(a, i);
        if (position_of(A(out), each) < 0) out = rt_append(out, each);
    }
    return out;
}
static V site_toArray(V v) {
    Range *range = range_of(v);
    int32_t size = rt_rangeSize(range->start, range->end);
    Array *out = size == 0 ? new_items(0) : new_ints(size);
    for (int32_t i = 0; i < size; i++) INTS(out)[i] = range->start + i;
    return &out->h;
}
static V site_pow(V v, V exponent) {
    double e = rt_unboxDouble(exponent);
    if (!is_array(v)) return rt_boxDouble(power_of(rt_unboxDouble(v), e));
    Array *a = A(v);
    if (v->tag == T_DOUBLES) {
        Array *out = new_doubles(a->size);
        for (int64_t i = 0; i < a->size; i++) DOUBLES(out)[i] = power_of(DOUBLES(a)[i], e) + 0.0;
        return &out->h;
    }
    Array *out = new_items(a->size);
    for (int64_t i = 0; i < a->size; i++) ITEMS(out)[i] = site_pow(element(a, i), exponent);
    return &unboxed(out)->h;
}
/* The exact value is rounded, halves away from zero; printf takes the even neighbour for those. */
static V site_format(V v, V count) {
    int digits = rt_unboxInt(count);
    double value = rt_unboxDouble(v);
    if (digits < 0 || digits > 100) fail("format takes 0 to 100 digits");
    char out[1500];
    double shifted = ldexp(fabs(value), digits + 1);
    if (shifted == floor(shifted)) {
        // only such a number can be half way, and it ends at the next digit or before
        int length = snprintf(out, sizeof out, "%.*f", digits + 1, value);
        int up = out[length - 1] >= '5';
        length -= digits == 0 ? 2 : 1;
        out[length] = 0;
        for (int i = length - 1; up; i--) {
            if (i < 0 || out[i] == '-') {
                memmove(out + i + 2, out + i + 1, (size_t) (length - i));
                out[i + 1] = '1';
                length++;
                break;
            }
            if (out[i] == '.') continue;
            if (out[i] != '9') { out[i]++; break; }
            out[i] = '0';
        }
    } else snprintf(out, sizeof out, "%.*f", digits, value);
    // there is no negative zero
    return text(out + (out[0] == '-' && strspn(out + 1, "0.") == strlen(out + 1)));
}
static V site_columns(V v, V range) {
    Array *rows = array(v), *out = new_items(rows->size);
    int32_t from = range_of(range)->start, to = range_of(range)->end;
    for (int64_t i = 0; i < rows->size; i++) {
        Array *row = array(element(rows, i));
        if (from < 0 || from > to || to > row->size) fail("columns out of range: %d to %d", from, to);
        ITEMS(out)[i] = &part(row, from, to)->h;
    }
    return &out->h;
}
static V site_count(V v, int rank) {
    Array *a = flattened(v, rank);
    int32_t total = 0;
    for (int64_t i = 0; i < a->size; i++) total += rt_unboxBool(element(a, i));
    return box(total);
}
static V take_or_drop(V v, V count, int take) {
    Array *a = array(v);
    int64_t size = rt_unboxInt(count) < a->size ? rt_unboxInt(count) : a->size;
    if (size < 0) fail("%s needs a size of 0 or more", take ? "take" : "drop");
    return &(take ? part(a, 0, size) : part(a, size, a->size))->h;
}
static V site_take(V v, V count) { return take_or_drop(v, count, 1); }
static V site_drop(V v, V count) { return take_or_drop(v, count, 0); }
static V join_with(V v, V separator, int only_strings) {
    Array *a = array(v);
    Buffer *b = (Buffer *) rt_buffer();
    for (int64_t i = 0; i < a->size; i++) {
        V each = element(a, i);
        if (only_strings && tag_of(each) != T_STRING) fail("join requires String elements");
        if (i > 0) put_string(b, string(separator));
        put_value(b, each);
        if (b->units > MAX_TEXT) fail("String is too long");
    }
    return &finished(b)->h;
}
static V site_join(V v, V separator) { return join_with(v, separator, 0); }
static V site_joinStrings(V v, V separator) { return join_with(v, separator, 1); }
static V site_cumsum(V v) {
    Array *a = array(v);
    if (a->size == 0) return v;
    if (longs(a)) {
        Array *out = new_items(a->size);
        int64_t total = 0;
        for (int64_t i = 0; i < a->size; i++) {
            if (__builtin_add_overflow(total, long_of(element(a, i)), &total)) fail("Long overflow");
            ITEMS(out)[i] = new_long(total);
        }
        return &out->h;
    }
    if (v->tag == T_INTS) {
        Array *out = new_ints(a->size);
        int64_t total = 0;
        for (int64_t i = 0; i < a->size; i++) {
            total += INTS(a)[i];
            if (total != (int32_t) total) fail("Int overflow");
            INTS(out)[i] = (int32_t) total;
        }
        return &out->h;
    }
    if (v->tag != T_DOUBLES) fail("Expected Double");
    Array *out = new_doubles(a->size);
    double total = 0;
    for (int64_t i = 0; i < a->size; i++) DOUBLES(out)[i] = total += DOUBLES(a)[i];
    // once out of range, a sum never comes back
    if (!(fabs(total) <= DBL_MAX)) fail("Double overflow");
    return &out->h;
}
static int longs(Array *a) { return a->h.tag == T_ITEMS && a->size > 0 && tag_of(ITEMS(a)[0]) == T_LONG; }
static V longs_fold(V v, int operation) {
    Array *a = array(v);
    if (a->size == 0) {
        if (operation != G_sum) fail("%s of an empty array", AGGREGATES[operation]);
        return new_long(0);
    }
    int64_t best = long_of(element(a, 0));
    for (int64_t i = 1; i < a->size; i++) {
        int64_t x = long_of(element(a, i));
        if (operation == G_sum) { if (__builtin_add_overflow(best, x, &best)) fail("Long overflow"); }
        else if (operation == G_min ? x < best : x > best) best = x;
    }
    return new_long(best);
}
static V rt_longsSum(V v) { return longs_fold(v, G_sum); }
static V rt_longsMin(V v) { return longs_fold(v, G_min); }
static V rt_longsMax(V v) { return longs_fold(v, G_max); }
static V site_product(V v, int doubles) {
    Array *a = array(v);
    V total = longs(a) ? new_long(1) : doubles ? new_double(1) : box(1);
    for (int64_t i = 0; i < a->size; i++) total = scalar_operation(total, element(a, i), O_MUL);
    return total;
}
static V extreme_at(V v, int sign, const char *name) {
    Array *a = array(v);
    if (a->size == 0) fail("%s of an empty array", name);
    int64_t best = 0;
    for (int64_t i = 1; i < a->size; i++) {
        if (order(element(a, i), element(a, best), "sorted requires matching element types") * sign > 0) best = i;
    }
    return box((int32_t) best);
}
static V site_argmax(V v) { return extreme_at(v, 1, "argmax"); }
static V site_argmin(V v) { return extreme_at(v, -1, "argmin"); }

static V site_mean(V v) {
    Array *a = array(v);
    if (a->size == 0) fail("mean of an empty array");
    double total = 0;
    for (int64_t i = 0; i < a->size; i++) total += v->tag == T_INTS ? INTS(a)[i] : rt_unboxDouble(element(a, i));
    return rt_boxDouble(total / (double) a->size);
}
static V site_dot(V left, V right, int doubles) {
    Array *a = array(left), *b = array(right);
    if (a->size != b->size) fail("Array lengths differ");
    if (left->tag == T_DOUBLES && right->tag == T_DOUBLES) {
        double total = 0;
        for (int64_t i = 0; i < a->size; i++) total += DOUBLES(a)[i] * DOUBLES(b)[i];
        return rt_boxDouble(total);
    }
    V total = doubles ? new_double(0) : box(0);
    for (int64_t i = 0; i < a->size; i++) {
        total = scalar_operation(total, scalar_operation(element(a, i), element(b, i), O_MUL), O_ADD);
    }
    return total;
}
static int all_doubles(Array *rows) {
    if (rows->size == 0) return 0;
    for (int64_t i = 0; i < rows->size; i++) {
        V row = element(rows, i);
        if (tag_of(row) != T_DOUBLES || A(row)->size != A(ITEMS(rows)[0])->size) return 0;
    }
    return 1;
}
static V site_matmul(V left, V right, int doubles) {
    Array *a = array(left), *b = array(right), *out = new_items(a->size);
    if (all_doubles(a) && all_doubles(b) && A(ITEMS(a)[0])->size == b->size) {
        int64_t width = A(ITEMS(b)[0])->size, depth = b->size;
        for (int64_t row = 0; row < a->size; row++) {
            Array *line = new_doubles(width);
            memset(line->data, 0, (size_t) width * 8);
            ITEMS(out)[row] = &line->h;
        }
        // in pieces that stay in the cache; every sum is still added up in the same order
        enum { WIDE = 512, DEEP_ = 64 };
        for (int64_t from = 0; from < width; from += WIDE) {
            int64_t count = width - from < WIDE ? width - from : WIDE;
            for (int64_t first = 0; first < depth; first += DEEP_) {
                int64_t last = depth - first < DEEP_ ? depth : first + DEEP_;
                for (int64_t row = 0; row < a->size; row++) {
                    double *restrict to = DOUBLES(A(ITEMS(out)[row])) + from;
                    const double *factors = DOUBLES(A(ITEMS(a)[row]));
                    int64_t k = first;
#define LINE(k) (DOUBLES(A(ITEMS(b)[k])) + from)
                    for (; k + 4 <= last; k += 4) {
                        const double *p = LINE(k), *q = LINE(k + 1), *r = LINE(k + 2), *s = LINE(k + 3);
                        double f = factors[k], g = factors[k + 1], h = factors[k + 2], j = factors[k + 3];
                        for (int64_t i = 0; i < count; i++) to[i] = to[i] + f * p[i] + g * q[i] + h * r[i] + j * s[i];
                    }
                    for (; k < last; k++) {
                        const double *p = LINE(k);
                        double f = factors[k];
                        for (int64_t i = 0; i < count; i++) to[i] += f * p[i];
                    }
#undef LINE
                }
            }
        }
        for (int64_t row = 0; row < a->size; row++) {
            double *line = DOUBLES(A(ITEMS(out)[row]));
            for (int64_t i = 0; i < width; i++) if (!(fabs(line[i] += 0.0) <= DBL_MAX)) fail("Double overflow");
        }
        return &out->h;
    }
    int64_t width = matrix_width(b);
    for (int64_t row = 0; row < a->size; row++) {
        Array *cells = new_items(width);
        for (int64_t i = 0; i < width; i++) ITEMS(cells)[i] = site_dot(ITEMS(a)[row], &column_of(b, i)->h, doubles);
        if (array(ITEMS(a)[row])->size != b->size) fail("Array lengths differ");
        ITEMS(out)[row] = &unboxed(cells)->h;
    }
    return &out->h;
}

/* ---- more text ---- */

static V site_split(V v, V separator) {
    String *s = string(v), *by = string(separator);
    if (by->length == 0) fail("split separator must not be empty");
    V parts = rt_builder(8);
    int64_t from = 0;
    for (int64_t at = find_from(s, by, 0); at >= 0; at = find_from(s, by, from)) {
        rt_addValue(parts, &part_of(s, from, at)->h);
        from = at + by->length;
    }
    rt_addValue(parts, &part_of(s, from, s->length)->h);
    return rt_built(parts);
}
static V site_repeat(V v, V times) {
    String *s = string(v);
    int32_t count = rt_unboxInt(times);
    if (count < 0) fail("repeat count must not be negative");
    if (units(s) * count > MAX_TEXT) fail("String is too long");
    String *out = new_string(NULL, s->length * count, points(s) * count);
    for (int32_t i = 0; i < count; i++) memcpy((char *) out->p + i * s->length, s->p, (size_t) s->length);
    return &out->h;
}
static V site_removePrefix(V v, V part) { String *s = string(v), *p = string(part); return starts(s, p) ? &part_of(s, p->length, s->length)->h : v; }
static V site_removeSuffix(V v, V part) { String *s = string(v), *p = string(part); return ends(s, p) ? &part_of(s, 0, s->length - p->length)->h : v; }
static V site_trim(V v) { return &strip(string(v))->h; }
#ifdef _WIN32
static wchar_t *wide(String *s, int *length) {
    int n = MultiByteToWideChar(CP_UTF8, 0, s->p, (int) s->length, NULL, 0);
    wchar_t *out = storage(n + 1, sizeof(wchar_t), 1);
    MultiByteToWideChar(CP_UTF8, 0, s->p, (int) s->length, out, n);
    out[n] = 0;
    if (length != NULL) *length = n;
    return out;
}
static String *narrow(const wchar_t *from, int n) {
    int length = WideCharToMultiByte(CP_UTF8, 0, from, n, NULL, 0, NULL, NULL);
    String *out = new_string(NULL, length, -1);
    WideCharToMultiByte(CP_UTF8, 0, from, n, (char *) out->p, length, NULL, NULL);
    return out;
}
#else
#include <wctype.h>
#endif
static V with_case(V v, int upper) {
    String *s = string(v);
    if (points(s) == s->length) {
        String *out = new_string(s->p, s->length, s->length);
        char *p = (char *) out->p;
        for (int64_t i = 0; i < s->length; i++) {
            if (upper ? p[i] >= 'a' && p[i] <= 'z' : p[i] >= 'A' && p[i] <= 'Z') p[i] ^= 32;
        }
        return &out->h;
    }
    if (upper) {
        Buffer *b = (Buffer *) rt_buffer();
        for (int64_t i = 0; i < s->length; i++) {
            if (i + 1 < s->length && !memcmp(s->p + i, "\xC3\x9F", 2)) { put(b, "SS", 2); i++; }
            else put(b, s->p + i, 1);
        }
        s = new_string(b->p, b->length, -1);
    }
#ifdef _WIN32
    int n;
    wchar_t *from = wide(s, &n), *to = storage(n + 1, sizeof(wchar_t), 1);
    if (n == 0) return v;
    LCMapStringEx(LOCALE_NAME_INVARIANT, upper ? LCMAP_UPPERCASE : LCMAP_LOWERCASE, from, n, to, n, NULL, NULL, 0);
    return &narrow(to, n)->h;
#else
    Buffer *b = (Buffer *) rt_buffer();
    for (int64_t i = 0; i < s->length;) {
        int length;
        char out[4];
        uint32_t c = decode(s->p + i, &length);
        i += length;
        put(b, out, encode((uint32_t) (upper ? towupper(c) : towlower(c)), out));
    }
    return &new_string(b->p, b->length, -1)->h;
#endif
}
static V site_lowercase(V v) { return with_case(v, 0); }
static V site_uppercase(V v) { return with_case(v, 1); }
static V site_chars(V v) {
    String *s = string(v);
    if (units(s) > MAX_ARRAY) fail("Array is too long");
    int64_t n = points(s), at = 0;
    Array *out = new_items(n);
    for (int64_t i = 0; i < n; i++) {
        ITEMS(out)[i] = one_character(s->p + at);
        at++;
        while (at < s->length && (s->p[at] & 0xC0) == 0x80) at++;
    }
    return &out->h;
}
static V site_find(V v, V part) {
    int64_t at = find_from(string(v), string(part), 0);
    return box(at < 0 ? -1 : (int32_t) count_points(S(v)->p, at));
}
static V site_reversedText(V v) {
    String *s = string(v), *out = new_string(NULL, s->length, points(s));
    char *to = (char *) out->p + s->length;
    for (int64_t i = 0; i < s->length;) {
        int64_t end = i + 1;
        while (end < s->length && (s->p[end] & 0xC0) == 0x80) end++;
        to -= end - i;
        memcpy(to, s->p + i, (size_t) (end - i));
        i = end;
    }
    return &out->h;
}
static int read_int(String *s, int32_t *value) {
    int64_t i = s->length > 0 && (s->p[0] == '-' || s->p[0] == '+'), total = 0;
    int good = i < s->length;
    for (; good && i < s->length; i++) {
        good = s->p[i] >= '0' && s->p[i] <= '9';
        total = total * 10 + (s->p[i] - '0');
        if (total > 2147483648) good = 0;
    }
    if (s->length > 0 && s->p[0] == '-') total = -total;
    *value = (int32_t) total;
    return good && total == *value;
}
static V to_int(String *s, V shown) {
    int32_t value;
    if (!read_int(s, &value)) fail_with("Not an Int: ", S(shown));
    return box(value);
}
static int64_t digits(String *s, int64_t at) { while (at < s->length && s->p[at] >= '0' && s->p[at] <= '9') at++; return at; }
static int read_double(String *s, double *value) {
    int64_t at = s->length > 0 && s->p[0] == '-', end = digits(s, at);
    int good = end > at;
    if (good && end < s->length && s->p[end] == '.') { at = end + 1; end = digits(s, at); good = end > at; }
    if (good && end < s->length && (s->p[end] == 'e' || s->p[end] == 'E')) {
        at = end + 1;
        at += at < s->length && (s->p[at] == '-' || s->p[at] == '+');
        end = digits(s, at);
        good = end > at;
    }
    if (!good || end != s->length) return 0;
    *value = strtod(new_string(s->p, s->length, -1)->p, NULL);
    return 1;
}
static double to_double(String *s, V shown) {
    double value;
    if (!read_double(s, &value)) fail_with("Not a Double: ", S(shown));
    return value;
}
static V site_toInt(V v) { return to_int(string(v), v); }
static V site_toDouble(V v) {
    double value = to_double(string(v), v);
    if (!(fabs(value) <= DBL_MAX)) fail_with("Not a Double: ", S(v));
    return new_double(value + 0.0);
}
static V site_toIntOrNull(V v) {
    int32_t value;
    return read_int(string(v), &value) ? box(value) : &NULL_;
}
static V site_toDoubleOrNull(V v) {
    double value;
    return read_double(string(v), &value) && fabs(value) <= DBL_MAX ? new_double(value + 0.0) : &NULL_;
}

/* ---- native functions ---- */

static double now(void) {
#ifdef _WIN32
    LARGE_INTEGER ticks, second;
    QueryPerformanceCounter(&ticks);
    QueryPerformanceFrequency(&second);
    return (double) ticks.QuadPart * 1000.0 / (double) second.QuadPart;
#else
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (double) t.tv_sec * 1e3 + (double) t.tv_nsec / 1e6;
#endif
}
#define I(v) rt_unboxInt(v)
static V nat_math_max(V a, V b) { return box(rt_maxInt(I(a), I(b))); }
static V nat_math_min(V a, V b) { return box(rt_minInt(I(a), I(b))); }
static V nat_math_clamp(V v, V low, V high) {
    if (I(low) > I(high)) fail("clamp requires lower <= upper");
    return box(rt_minInt(rt_maxInt(I(v), I(low)), I(high)));
}
static V nat_math_pow(V b, V e) {
    int32_t base = I(b), exponent = I(e), total = 1;
    if (exponent < 0) fail("pow requires a non-negative exponent");
    if (base == 0) return box(exponent == 0);
    if (base == 1) return box(1);
    if (base == -1) return box(exponent % 2 == 0 ? 1 : -1);
    for (int32_t i = 0; i < exponent; i++) if (__builtin_mul_overflow(total, base, &total)) fail("Integer overflow");
    return box(total);
}
static V nat_math_gcd(V a, V b) {
    int64_t x = llabs((int64_t) I(a)), y = llabs((int64_t) I(b));
    while (y != 0) { int64_t t = x % y; x = y; y = t; }
    if (x > INT32_MAX) fail("Integer overflow");
    return box((int32_t) x);
}
static V nat_math_isqrt(V v) {
    if (I(v) < 0) fail("isqrt requires a non-negative argument");
    return box((int32_t) floor(sqrt(I(v))));
}
static V nat_string_reverse(V v) { return site_reversedText(v); }
static V nat_string_substring(V v, V from, V to) {
    String *s = string(v);
    if (I(from) < 0 || I(from) > I(to) || I(to) > points(s)) fail("substring out of range: %d to %d", I(from), I(to));
    return &part_of(s, bytes_of(s, I(from)), bytes_of(s, I(to)))->h;
}
static V nat_string_indexOf(V v, V part) { return site_find(v, part); }
static int64_t occurrences(String *s, String *part) {
    int64_t count = 0;
    for (int64_t at = find_from(s, part, 0); at >= 0; at = find_from(s, part, at + part->length)) count++;
    return count;
}
static V nat_string_replace(V v, V part, V with) {
    String *s = string(v), *old = string(part), *new = string(with);
    if (old->length == 0) fail("replace requires a non-empty part");
    if (units(s) + occurrences(s, old) * (units(new) - units(old)) > MAX_TEXT) fail("replace result is too long");
    Buffer *b = (Buffer *) rt_buffer();
    int64_t from = 0;
    for (int64_t at = find_from(s, old, 0); at >= 0; at = find_from(s, old, from)) {
        put(b, s->p + from, at - from);
        put(b, new->p, new->length);
        from = at + old->length;
    }
    put(b, s->p + from, s->length - from);
    return &new_string(b->p, b->length, -1)->h;
}
static V nat_string_padStart(V v, V count, V with) {
    String *s = string(v), *fill = string(with);
    int32_t width = I(count);
    if (fill->length == 0) fail("padStart requires a non-empty fill");
    if (width < 0 || width > 10000) fail("padStart width out of range");
    Buffer *b = (Buffer *) rt_buffer();
    int64_t missing = width - units(s);
    for (int64_t at = 0; missing > 0;) {
        int length;
        uint32_t c = decode(fill->p + at, &length);
        // half a character cannot be written
        if (c >= 0x10000 && missing == 1) put(b, "?", 1);
        else put(b, fill->p + at, length);
        missing -= c >= 0x10000 ? 2 : 1;
        at = at + length < fill->length ? at + length : 0;
    }
    put(b, s->p, s->length);
    return &new_string(b->p, b->length, -1)->h;
}
static int32_t exact(int64_t value) { if (value != (int32_t) value) fail("Integer overflow"); return (int32_t) value; }
static Array *int_array(V v) { Array *a = array(v); if (a->size > 0 && v->tag != T_INTS) fail("Expected Int"); return a; }
static int64_t wide_sum(Array *a) { int64_t total = 0; for (int64_t i = 0; i < a->size; i++) total += INTS(a)[i]; return total; }
static V nat_array_sum(V v) { return box(exact(wide_sum(int_array(v)))); }
static V nat_array_max(V v) { if (int_array(v)->size == 0) fail("max of an empty array"); return box(rt_intsMax(v)); }
static V nat_array_min(V v) { if (int_array(v)->size == 0) fail("min of an empty array"); return box(rt_intsMin(v)); }
static V nat_array_mean(V v) {
    Array *a = int_array(v);
    if (a->size == 0) fail("mean of an empty array");
    return box((int32_t) (wide_sum(a) / a->size));
}
static V nat_array_indexOf(V v, V value) { return box(rt_position(v, value)); }
static int64_t clipped(V count, Array *a) { return I(count) < 0 ? 0 : I(count) > a->size ? a->size : I(count); }
static V nat_array_take(V v, V count) { Array *a = int_array(v); return &part(a, 0, clipped(count, a))->h; }
static V nat_array_drop(V v, V count) { Array *a = int_array(v); return &part(a, clipped(count, a), a->size)->h; }
static V nat_array_rangeOf(V from, V to) {
    int64_t count = (int64_t) I(to) - I(from);
    if (count < 0 || count > 10000) fail("rangeOf size out of range");
    return site_toArray(rt_range(I(from), I(to)));
}
static V nat_string_codes(V v) {
    String *s = string(v);
    if (units(s) > MAX_ARRAY) fail("Array is too long");
    int64_t n = points(s), at = 0;
    if (n == 0) return &new_items(0)->h;
    Array *out = new_ints(n);
    for (int64_t i = 0; i < n; i++) {
        int length;
        INTS(out)[i] = (int32_t) decode(s->p + at, &length);
        at += length;
    }
    return &out->h;
}
static V nat_string_fromCodes(V v, V from, V to) {
    Array *a = int_array(v);
    if (I(from) < 0 || I(from) > I(to) || I(to) > a->size) fail("fromCodes out of range: %d to %d", I(from), I(to));
    int64_t bytes = 0, count = I(to) - I(from);
    for (int64_t i = I(from); i < I(to); i++) {
        int32_t c = INTS(a)[i];
        if (c < 0 || c > 0x10FFFF || (c >= 0xD800 && c < 0xE000)) fail("Not a character code: %d", c);
        bytes += c < 0x80 ? 1 : c < 0x800 ? 2 : c < 0x10000 ? 3 : 4;
    }
    if (count == 1 && bytes == 1) return &ascii[INTS(a)[I(from)]].h;
    String *s = new_string(NULL, bytes, count);
    char *p = (char *) s->p;
    for (int64_t i = I(from); i < I(to); i++) p += encode((uint32_t) INTS(a)[i], p);
    return &s->h;
}
static V nat_string_toInt(V v) { return to_int(trim(string(v)), v); }
static V nat_string_toDouble(V v) { return rt_boxDouble(to_double(trim(string(v)), v)); }
static int32_t check_size(int64_t size) {
    if (size < 0 || size > MAX_ARRAY) fail("Array size out of range: %lld", (long long) size);
    return (int32_t) size;
}
static V nat_array_filled(V count, V value) {
    int32_t size = check_size(I(count));
    Array *out = size == 0 ? new_items(0) : new_doubles(size);
    double x = rt_unboxDouble(value);
    for (int32_t i = 0; i < size; i++) DOUBLES(out)[i] = x;
    return &out->h;
}
static V nat_array_filledMatrix(V rows, V columns, V value) {
    V row = nat_array_filled(columns, value);
    check_size((int64_t) I(rows) * (I(columns) > 1 ? I(columns) : 1));
    int32_t size = check_size(I(rows));
    Array *out = new_items(size);
    for (int32_t i = 0; i < size; i++) ITEMS(out)[i] = row;
    return &out->h;
}
static V nat_array_identity(V count) {
    int32_t size = check_size(I(count));
    check_size((int64_t) size * size);
    Array *out = new_items(size);
    for (int32_t i = 0; i < size; i++) {
        V row = nat_array_filled(count, new_double(0));
        DOUBLES(A(row))[i] = 1;
        ITEMS(out)[i] = row;
    }
    return &out->h;
}
/* java.util.Random, whose algorithm is specified */
typedef struct { uint64_t seed; double kept; int has; } Random;
static Random random_from(int32_t seed) { return (Random) {((uint64_t) (int64_t) seed ^ 0x5DEECE66DuLL) & 0xFFFFFFFFFFFFuLL, 0, 0}; }
static int64_t random_bits(Random *r, int bits) {
    r->seed = (r->seed * 0x5DEECE66DuLL + 0xB) & 0xFFFFFFFFFFFFuLL;
    return (int64_t) (r->seed >> (48 - bits));
}
static double random_double(Random *r) {
    int64_t high = random_bits(r, 26) << 27;
    return (double) (high + random_bits(r, 27)) * 0x1.0p-53;
}
/* The logarithm of fdlibm for 0 < x < 1, which java.util.Random is specified to use; others differ in the last digit. */
static double exact_log(double x) {
    const double high = 6.93147180369123816490e-01, low = 1.90821492927058770002e-10;
    uint64_t bits;
    memcpy(&bits, &x, 8);
    int32_t top = (int32_t) (bits >> 32), k = (top >> 20) - 1023;
    top &= 0xfffff;
    int32_t i = (top + 0x95f64) & 0x100000;
    bits = (uint64_t) (uint32_t) (top | (i ^ 0x3ff00000)) << 32 | (uint32_t) bits;
    memcpy(&x, &bits, 8);
    k += i >> 20;
    double f = x - 1, dk = k;
    if ((0xfffff & (2 + top)) < 3) {
        if (f == 0) return dk * high + dk * low;
        double r = f * f * (0.5 - 0.33333333333333333 * f);
        return k == 0 ? f - r : dk * high - ((r - dk * low) - f);
    }
    double s = f / (2 + f), z = s * s, w = z * z;
    double t1 = w * (3.999999999940941908e-01 + w * (2.222219843214978396e-01 + w * 1.531383769920937332e-01));
    double t2 = z * (6.666666666666735130e-01 + w * (2.857142874366239149e-01 + w * (1.818357216161805012e-01 + w * 1.479819860511658591e-01)));
    double r = t2 + t1;
    if (((top - 0x6147a) | (0x6b851 - top)) > 0) {
        double half = 0.5 * f * f;
        return k == 0 ? f - (half - s * (half + r)) : dk * high - ((half - (s * (half + r) + dk * low)) - f);
    }
    return k == 0 ? f - s * (f - r) : dk * high - ((s * (f - r) - dk * low) - f);
}
static double random_normal(Random *r) {
    if (r->has) { r->has = 0; return r->kept; }
    double a, b, s;
    do {
        a = 2 * random_double(r) - 1;
        b = 2 * random_double(r) - 1;
        s = a * a + b * b;
    } while (s >= 1 || s == 0);
    double factor = sqrt(-2 * exact_log(s) / s);
    r->kept = b * factor;
    r->has = 1;
    return a * factor;
}
static V random_array(V seed, V count, double (*next)(Random *)) {
    Random r = random_from(I(seed));
    int32_t size = check_size(I(count));
    Array *out = size == 0 ? new_items(0) : new_doubles(size);
    for (int32_t i = 0; i < size; i++) DOUBLES(out)[i] = next(&r) + 0.0;
    return &out->h;
}
static V nat_array_random(V seed, V count) { return random_array(seed, count, random_double); }
static V nat_array_randomNormal(V seed, V count) { return random_array(seed, count, random_normal); }
static V nat_core_fail(V message) { fail_text(string(message)); }
static V nat_time_millis(void) { return new_double(now()); }
/* milliseconds since 1970-01-01T00:00Z */
static V nat_time_epochMillis(void) {
#ifdef _WIN32
    FILETIME t;
    GetSystemTimeAsFileTime(&t);
    uint64_t ticks = ((uint64_t) t.dwHighDateTime << 32) | t.dwLowDateTime;
    return new_long((int64_t) (ticks / 10000) - 11644473600000LL);
#else
    struct timespec t;
    clock_gettime(CLOCK_REALTIME, &t);
    return new_long((int64_t) t.tv_sec * 1000 + t.tv_nsec / 1000000);
#endif
}
/* the offset of this machine's time zone from UTC now, in minutes */
static V nat_time_zoneOffset(void) {
    time_t now_ = time(NULL);
    struct tm local, utc;
#ifdef _WIN32
    localtime_s(&local, &now_);
    gmtime_s(&utc, &now_);
#else
    localtime_r(&now_, &local);
    gmtime_r(&now_, &utc);
#endif
    int64_t minutes = ((int64_t) local.tm_hour * 60 + local.tm_min) - ((int64_t) utc.tm_hour * 60 + utc.tm_min);
    int days = local.tm_yday - utc.tm_yday;
    if (days > 1 || (days < 0 && days > -300)) minutes -= 1440; else if (days == 1 || days < -300) minutes += 1440;
    return box((int32_t) minutes);
}
static V nat_string_count(V v, V part) {
    if (string(part)->length == 0) fail("count requires a non-empty part");
    return box((int32_t) occurrences(string(v), string(part)));
}
static V nat_string_words(V v) {
    String *s = trim(string(v));
    V words = rt_builder(8);
    for (int64_t at = 0; at < s->length;) {
        int64_t end = at;
#define SPACE(c) ((c) == ' ' || ((c) >= 9 && (c) <= 13))
        while (end < s->length && !SPACE(s->p[end])) end++;
        rt_addValue(words, &part_of(s, at, end)->h);
        while (end < s->length && SPACE(s->p[end])) end++;
        at = end;
    }
    return rt_built(words);
}
static V nat_string_lines(V v) {
    String *s = string(v);
    V lines = rt_builder(8);
    int64_t from = 0;
    for (int64_t at = 0; at < s->length;) {
        int length;
        uint32_t c = decode(s->p + at, &length);
        if (c == '\r' && at + 1 < s->length && s->p[at + 1] == '\n') length = 2;
        if ((c >= 10 && c <= 13) || c == 0x85 || c == 0x2028 || c == 0x2029) {
            rt_addValue(lines, &part_of(s, from, at)->h);
            from = at + length;
        }
        at += length;
    }
    rt_addValue(lines, &part_of(s, from, s->length)->h);
    return rt_built(lines);
}
static V nat_string_isDigits(V v) { String *s = string(v); return rt_boxBool(s->length > 0 && digits(s, 0) == s->length); }
static uint32_t random_step(int32_t seed) {
    uint32_t x = seed == 0 ? 0x2545F491u : (uint32_t) seed;
    x ^= x << 13; x ^= x >> 17; x ^= x << 5;
    return x;
}
static V nat_random_next(V seed) { return box((int32_t) random_step(I(seed))); }
static V nat_random_between(V seed, V low, V high) {
    if (I(low) > I(high)) fail("between requires low <= high");
    int64_t span = (int64_t) I(high) - I(low) + 1;
    return box((int32_t) (I(low) + random_step(I(seed)) % span));
}
static V nat_random_shuffle(V seed, V v) {
    Array *a = copy_of(int_array(v));
    uint32_t state = (uint32_t) I(seed);
    for (int64_t k = a->size - 1; k > 0; k--) {
        state = random_step((int32_t) state);
        int64_t other = state % (uint64_t) (k + 1);
        int32_t swap = INTS(a)[k];
        INTS(a)[k] = INTS(a)[other];
        INTS(a)[other] = swap;
    }
    return &a->h;
}
static int leap(int32_t year) { return year % 4 == 0 && (year % 100 != 0 || year % 400 == 0); }
static int32_t month_length(int32_t year, int32_t month) {
    static const int8_t lengths[] = {31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
    return month == 2 && leap(year) ? 29 : lengths[month - 1];
}
/* days since 0000-03-01 */
static int64_t day_number(V y, V m, V d) {
    int32_t year = I(y), month = I(m), day = I(d);
    if (year < 1 || year > 9999 || month < 1 || month > 12 || day < 1 || day > month_length(year, month)) fail("Invalid date");
    if (month < 3) { year--; month += 12; }
    return 365LL * year + year / 4 - year / 100 + year / 400 + (153 * (month - 3) + 2) / 5 + day - 1;
}
static V nat_time_isLeapYear(V year) { return rt_boxBool(leap(I(year))); }
static V nat_time_daysInMonth(V year, V month) { day_number(year, month, box(1)); return box(month_length(I(year), I(month))); }
static V nat_time_dayOfWeek(V year, V month, V day) { return box((int32_t) ((day_number(year, month, day) + 2) % 7)); }
static V nat_time_daysBetween(V y1, V m1, V d1, V y2, V m2, V d2) {
    int64_t first = day_number(y1, m1, d1);
    return box((int32_t) (day_number(y2, m2, d2) - first));
}

/* ---- input, output and files ---- */

static char out_buffer[1 << 16];
static size_t out_used;
static int interactive;
static void flush_now(void) {
    fwrite(out_buffer, 1, out_used, stdout);
    fflush(stdout);
    out_used = 0;
}
static void flush(void) { LOCKED(output_lock, flush_now()); }
static void write_out(const char *bytes, size_t length) {
    if (length > sizeof out_buffer - out_used) {
        fwrite(out_buffer, 1, out_used, stdout);
        out_used = 0;
        if (length > sizeof out_buffer) { fwrite(bytes, 1, length, stdout); return; }
    }
    memcpy(out_buffer + out_used, bytes, length);
    out_used += length;
}
static void write_line(String *s) {
    write_out(s->p, (size_t) s->length);
#ifdef _WIN32
    write_out("\r\n", 2);
#else
    write_out("\n", 1);
#endif
    if (interactive) flush_now();
}
static void print(V v) {
    String *s = S(rt_show(v));
    LOCKED(output_lock, write_line(s));
}

#define MAX_INPUT (1 << 20)
static V nat_io_hasLine(void) {
    flush();
    int c = getc(stdin);
    if (c != EOF) ungetc(c, stdin);
    return rt_boxBool(c != EOF);
}
static void read_line(Buffer *b) {
    int c = getc(stdin);
    if (c == EOF) { b->length = -1; return; }
    for (; c != EOF && c != '\n'; c = getc(stdin)) {
        if (b->length >= MAX_INPUT) { b->length = -2; return; }
        char byte = (char) c;
        put(b, &byte, 1);
    }
    if (b->length > 0 && b->p[b->length - 1] == '\r') b->length--;
}
static V nat_io_readLine(void) {
    flush();
    Buffer *b = (Buffer *) rt_buffer();
    LOCKED(input_lock, read_line(b));
    if (b->length == -1) fail("No more input; check io.hasLine first");
    if (b->length == -2) fail("Input line is too long");
    return &new_string(b->p, b->length, -1)->h;
}
/* Text that takes this many bytes, which is how some programs say how long a message is. */
static V nat_io_readText(V bytes) {
    flush();
    int32_t size = rt_unboxInt(bytes);
    if (size < 0 || size > MAX_INPUT) fail("Cannot read %d bytes at once", size);
    Buffer *b = (Buffer *) rt_buffer();
    size_t got = 0;
    char part[4096];
    LOCKED(input_lock, while (got < (size_t) size) {
        size_t wanted = (size_t) size - got < sizeof part ? (size_t) size - got : sizeof part;
        size_t count = fread(part, 1, wanted, stdin);
        if (count == 0) break;
        put(b, part, (int) count);
        got += count;
    });
    if (got < (size_t) size) fail("The input ended too early");
    return &new_string(b->p, b->length, -1)->h;
}
static V nat_io_args(void);
static V nat_io_write(V part) {
    String *s = string(part);
    LOCKED(output_lock, (write_out(s->p, (size_t) s->length), flush_now()));
    return &TRUE_;
}
static V nat_io_writeError(V message) {
    flush();
    String *s = string(message);
    fprintf(stderr, "%.*s\n", (int) s->length, s->p);
    fflush(stderr);
    return &TRUE_;
}

static int allow_files;
#ifdef LUNET_MACHINE
#define LEAVE "run"
#else
#define LEAVE "build"
#endif
static void file_access(void) { if (!allow_files) fail("File access is off; " LEAVE " with --allow-files"); }
COLD __attribute__((noreturn)) static void file_failed(const char *message, V path) { fail_with(message, S(path)); }
/* Whether this can be the name of a file, as Java sees it. Windows itself would drop a space at the end of a name,
   and read `a:b` as a part of the file a. */
static int is_path(V path) {
    String *s = string(path);
    if (memchr(s->p, 0, (size_t) s->length)) return 0;
#ifdef _WIN32
    for (int64_t i = 0; i < s->length; i++) {
        unsigned char c = (unsigned char) s->p[i];
        int last = i + 1 == s->length || s->p[i + 1] == '/' || s->p[i + 1] == '\\';
        if (c < ' ' || strchr("<>\"|?*", c) || (c == ' ' && last)) return 0;
        if (c == ':' && (i != 1 || (s->p[0] | 32) < 'a' || (s->p[0] | 32) > 'z')) return 0;
    }
#endif
    return 1;
}
/* Java leaves out the separators at the end of a path. */
static V file_path(V path) {
    String *s = string(path);
    int64_t length = s->length;
#ifdef _WIN32
    while (length > 1 && (s->p[length - 1] == '/' || s->p[length - 1] == '\\') && s->p[length - 2] != ':') length--;
#else
    while (length > 1 && s->p[length - 1] == '/') length--;
#endif
    return length == s->length ? path : &new_string(s->p, length, -1)->h;
}
static FILE *open_file(V path, const char *mode) {
    if (!is_path(path)) return NULL;
    path = file_path(path);
#ifdef _WIN32
    wchar_t wide_mode[4] = {(wchar_t) mode[0], (wchar_t) mode[1], 0, 0};
    return _wfopen(wide(string(path), NULL), wide_mode);
#else
    return fopen(new_string(S(path)->p, S(path)->length, -1)->p, mode);
#endif
}
static int is_file(V path) {
    if (!is_path(path)) return 0;
    path = file_path(path);
#ifdef _WIN32
    /* a device such as NUL has attributes too, but its full name starts with \\.\ */
    wchar_t full[16];
    DWORD length = GetFullPathNameW(wide(S(path), NULL), 16, full, NULL);
    if (length < 16 && !wcsncmp(full, L"\\\\.\\", 4)) return 0;
    DWORD kind = GetFileAttributesW(wide(string(path), NULL));
    return kind != INVALID_FILE_ATTRIBUTES && !(kind & FILE_ATTRIBUTE_DIRECTORY);
#else
    struct stat info;
    return stat(new_string(string(path)->p, S(path)->length, -1)->p, &info) == 0 && S_ISREG(info.st_mode);
#endif
}
static V nat_io_readFile(V path) {
    file_access();
    FILE *file = is_file(path) ? open_file(path, "rb") : NULL;
    if (file == NULL) file_failed("readFile failed: ", path);
    String *s = new_string(NULL, MAX_INPUT + 1, -1);
    size_t length = fread((char *) s->p, 1, MAX_INPUT + 1, file);
    fclose(file);
    if (length > MAX_INPUT) file_failed("File is too large: ", path);
    return &new_string(s->p, (int64_t) length, -1)->h;
}
static V write_file(V path, V content, const char *mode, const char *message) {
    file_access();
    FILE *file = open_file(path, mode);
    if (file == NULL) file_failed(message, path);
    size_t length = (size_t) string(content)->length;
    int good = fwrite(S(content)->p, 1, length, file) == length;
    if (fclose(file) != 0 || !good) file_failed(message, path);
    return &TRUE_;
}
static V nat_io_writeFile(V path, V content) { return write_file(path, content, "wb", "writeFile failed: "); }
static V nat_io_appendFile(V path, V content) { return write_file(path, content, "ab", "appendFile failed: "); }
static V nat_io_deleteFile(V path) {
    file_access();
    V given = path;
    path = file_path(path);
#ifdef _WIN32
    if (!is_file(path) || !DeleteFileW(wide(string(path), NULL))) file_failed("deleteFile failed: ", given);
#else
    if (!is_file(path) || unlink(new_string(string(path)->p, S(path)->length, -1)->p) != 0) file_failed("deleteFile failed: ", given);
#endif
    return &TRUE_;
}
static V nat_io_fileExists(V path) { file_access(); return rt_boxBool(is_file(path)); }
static int is_directory(V path) {
    if (!is_path(path) || string(path)->length == 0) return 0;
    path = file_path(path);
#ifdef _WIN32
    DWORD kind = GetFileAttributesW(wide(S(path), NULL));
    return kind != INVALID_FILE_ATTRIBUTES && (kind & FILE_ATTRIBUTE_DIRECTORY);
#else
    struct stat info;
    return stat(new_string(S(path)->p, S(path)->length, -1)->p, &info) == 0 && S_ISDIR(info.st_mode);
#endif
}
static V nat_io_directoryExists(V path) { file_access(); return rt_boxBool(is_directory(path)); }
static V nat_io_createDirectory(V path) {
    file_access();
    if (is_directory(path)) return &TRUE_;
    V given = path;
    if (!is_path(path) || string(path)->length == 0) file_failed("createDirectory failed: ", given);
    path = file_path(path);
#ifdef _WIN32
    if (!CreateDirectoryW(wide(S(path), NULL), NULL)) file_failed("createDirectory failed: ", given);
#else
    if (mkdir(new_string(S(path)->p, S(path)->length, -1)->p, 0777) != 0) file_failed("createDirectory failed: ", given);
#endif
    return &TRUE_;
}
static V nat_io_deleteDirectory(V path) {
    file_access();
    V given = path;
    if (!is_directory(path)) file_failed("deleteDirectory failed: ", given);
    path = file_path(path);
#ifdef _WIN32
    if (!RemoveDirectoryW(wide(S(path), NULL))) file_failed("deleteDirectory failed: ", given);
#else
    if (rmdir(new_string(S(path)->p, S(path)->length, -1)->p) != 0) file_failed("deleteDirectory failed: ", given);
#endif
    return &TRUE_;
}
/* A new folder that no other program uses. */
static V nat_io_temporaryDirectory(void) {
    file_access();
#ifdef _WIN32
    wchar_t folder[MAX_PATH + 1], path[MAX_PATH + 64];
    DWORD length = GetTempPathW(MAX_PATH + 1, folder);
    if (length > 0 && length <= MAX_PATH) for (unsigned i = 0; i < 10000; i++) {
        swprintf(path, MAX_PATH + 64, L"%lslunet-%lx-%llx-%x", folder, GetCurrentProcessId(), GetTickCount64(), i);
        if (CreateDirectoryW(path, NULL)) return &narrow(path, (int) wcslen(path))->h;
        if (GetLastError() != ERROR_ALREADY_EXISTS) break;
    }
#else
    char path[] = "/tmp/lunet-XXXXXX";
    if (mkdtemp(path) != NULL) return text(path);
#endif
    fail("temporaryDirectory failed");
}
static V nat_io_listFiles(V path) {
    file_access();
    if (!is_path(path)) file_failed("listFiles failed: ", path);
    V names = rt_builder(8);
#ifdef _WIN32
    WIN32_FIND_DATAW entry;
    HANDLE search = FindFirstFileW(wide(S(rt_concat(path, text("\\*"))), NULL), &entry);
    if (search == INVALID_HANDLE_VALUE) file_failed("listFiles failed: ", path);
    do {
        if (!wcscmp(entry.cFileName, L".") || !wcscmp(entry.cFileName, L"..")) continue;
        rt_addValue(names, &narrow(entry.cFileName, (int) wcslen(entry.cFileName))->h);
    } while (FindNextFileW(search, &entry));
    FindClose(search);
#else
    DIR *directory = opendir(new_string(string(path)->p, S(path)->length, -1)->p);
    if (directory == NULL) file_failed("listFiles failed: ", path);
    for (struct dirent *entry; (entry = readdir(directory)) != NULL;) {
        if (strcmp(entry->d_name, ".") && strcmp(entry->d_name, "..")) rt_addValue(names, text(entry->d_name));
    }
    closedir(directory);
#endif
    Array *sorted = A(site_sorted(rt_built(names)));
    return &part(sorted, 0, sorted->size < 10000 ? sorted->size : 10000)->h;
}

/* ---- threads ---- */

/* The stack is only reserved: memory is used as the recursion deepens. 4GB gives about 4 million calls of the
 * instruction runner and tens of millions in a translated program. Where so much cannot be reserved, less is tried. */
#define STACK_SIZE (sizeof(void *) >= 8 ? (size_t) 4 << 30 : (size_t) 256 << 20)
#define LEAST_STACK ((size_t) 64 << 20)
static LOCAL size_t stack_size = STACK_SIZE;
static void use_stack(char *here) {
    stack_base = (char *) ((uintptr_t) here & ~(uintptr_t) 7);
    stack_end = stack_base - stack_size + (1 << 20);
}
typedef struct { void (*body)(void); size_t size; } Start;
static Start thread_starts[64];
static int threads_started;
/* Runs the body in a thread with a large stack. */
#ifdef _WIN32
typedef HANDLE Thread;
static DWORD WINAPI thread_main(void *start) {
    stack_size = ((Start *) start)->size;
    ((Start *) start)->body();
    return 0;
}
static int start_thread(Thread *thread, void (*body)(void)) {
    int slot = __atomic_fetch_add(&threads_started, 1, __ATOMIC_RELAXED);
    Start *start = &thread_starts[slot < 63 ? slot : 63];
    for (size_t size = STACK_SIZE; size >= LEAST_STACK; size /= 2) {
        *start = (Start) {body, size};
        *thread = CreateThread(NULL, size, thread_main, start, STACK_SIZE_PARAM_IS_A_RESERVATION, NULL);
        if (*thread != NULL) return 1;
    }
    return 0;
}
#else
typedef pthread_t Thread;
static void *thread_main(void *start) {
    stack_size = ((Start *) start)->size;
    ((Start *) start)->body();
    return NULL;
}
static int start_thread(Thread *thread, void (*body)(void)) {
    int slot = __atomic_fetch_add(&threads_started, 1, __ATOMIC_RELAXED);
    Start *start = &thread_starts[slot < 63 ? slot : 63];
    for (size_t size = STACK_SIZE; size >= LEAST_STACK; size /= 2) {
        pthread_attr_t attributes;
        pthread_attr_init(&attributes);
        pthread_attr_setstacksize(&attributes, size);
        *start = (Start) {body, size};
        int made = pthread_create(thread, &attributes, thread_main, start) == 0;
        pthread_attr_destroy(&attributes);
        if (made) return 1;
    }
    return 0;
}
#endif

/* ---- tasks ----
 * Every task runs in a thread with a heap of its own. Starting one copies what its expression uses and all global
 * variables into the new heap, and awaiting it copies the result out again, so that no two threads ever see the same
 * object and each collector only has to know its own thread. */
#ifdef LUNET_THREADS

#define MAX_TASKS 32
#define FIELDS(X) X(heap) X(pages) X(marks) X(page_limit) X(page_top) X(page_ready) X(small_hint) X(large_hint) X(allocated) \
    X(threshold) X(free_at) X(free_end) X(sweeping) X(waiting) X(sweep_slot) X(work) X(work_count) X(work_room) X(live)
/* the variables of one heap while no thread uses it */
typedef struct {
#define FIELD(name) __typeof__(name) name;
    FIELDS(FIELD)
#undef FIELD
} Memory;
static void save_memory(Memory *to) {
#define FIELD(name) memcpy(&to->name, &name, sizeof name);
    FIELDS(FIELD)
#undef FIELD
}
static void load_memory(const Memory *from) {
#define FIELD(name) memcpy(&name, &from->name, sizeof name);
    FIELDS(FIELD)
#undef FIELD
}

typedef struct {
    Obj h;
    /* handed over to the thread that runs the task */
    V function, *references;
    char *scalars;
    Memory memory;
    /* set before `done`, and only read after it */
    V result;
    char *message;
    int64_t length;
    int place, failed;
    int done, observed, cancelled;
} Task;
static Task tasks[MAX_TASKS];
/* how many were started, which only the program itself does, and how many a thread has begun with */
static int task_count, taken, workers;
static LOCAL Task *current;
static Lock task_lock = UNLOCKED;
static Signal task_started = NO_SIGNAL, task_done = NO_SIGNAL;

/* Where this thread keeps the global variables of the program: values and objects, and the rest. */
static void task_globals(V **references, size_t *count, char **scalars, size_t *size);

/* Copies values out of one heap with everything they lead to; what was shared stays shared. */
typedef struct {
    uintptr_t from, size;
    V *keys, *values, *open;
    size_t room, count, open_room, open_count;
} Copier;
static void *checked_memory(void *memory) {
    if (memory == NULL) { fputs("Lunet: Out of memory\n", stderr); _Exit(1); }
    return memory;
}
static size_t copier_slot(Copier *c, V key) {
    size_t at = (size_t) (((uint64_t) (uintptr_t) key >> 4) * 0x9E3779B97F4A7C15u >> 20) & (c->room - 1);
    while (c->keys[at] != NULL && c->keys[at] != key) at = (at + 1) & (c->room - 1);
    return at;
}
static void copier_open(Copier *c, V v) {
    if (c->open_count == c->open_room) {
        c->open_room = c->open_room ? c->open_room * 2 : 64;
        c->open = checked_memory(realloc(c->open, c->open_room * sizeof(V)));
    }
    c->open[c->open_count++] = v;
}
static V copied(Copier *c, V v) {
    // what is outside of the heap never changes: texts of the program, single values and tasks
    if (is_int(v) || (uintptr_t) v - c->from >= c->size) return v;
    if (c->count * 2 >= c->room) {
        Copier old = *c;
        c->room = old.room ? old.room * 2 : 256;
        c->keys = checked_memory(calloc(c->room, sizeof(V)));
        c->values = checked_memory(malloc(c->room * sizeof(V)));
        for (size_t i = 0; i < old.room; i++) {
            if (old.keys[i] == NULL) continue;
            size_t at = copier_slot(c, old.keys[i]);
            c->keys[at] = old.keys[i];
            c->values[at] = old.values[i];
        }
        free(old.keys);
        free(old.values);
    }
    size_t at = copier_slot(c, v);
    if (c->keys[at] != NULL) return c->values[at];
    V result;
    size_t size = 0;
    int plain = 0;
    switch (kind_of(v)) {
        case T_STRING: result = &new_string(S(v)->p, S(v)->length, S(v)->points)->h; break;
        case T_INTS: result = &new_ints(A(v)->size)->h; memcpy(A(result)->data, A(v)->data, (size_t) A(v)->size * 4); break;
        case T_DOUBLES: result = &new_doubles(A(v)->size)->h; memcpy(A(result)->data, A(v)->data, (size_t) A(v)->size * 8); break;
        case T_ITEMS:
            result = &new_items(A(v)->size)->h;
            memcpy(A(result)->data, A(v)->data, (size_t) A(v)->size * sizeof(V));
            copier_open(c, result);
            break;
        case T_DOUBLE: size = sizeof(Double); plain = 1; break;
        case T_LONG: size = sizeof(Long); plain = 1; break;
        case T_RANGE: size = sizeof(Range); plain = 1; break;
        case T_RESULT: size = sizeof(Result); break;
        case T_CELL: size = sizeof(Cell); break;
        case T_OBJECT: {
            const TypeInfo *type = &TYPES[v->tag >> 8];
            size = type->size;
            plain = strchr(type->fields, 'R') == NULL;
            break;
        }
        default: fputs("Lunet: A task cannot use this value\n", stderr); _Exit(1);
    }
    if (size > 0) {
        result = allocate(size, plain);
        memcpy(result, v, size);
        if (!plain) copier_open(c, result);
    }
    c->keys[at] = v;
    c->values[at] = result;
    c->count++;
    return result;
}
/* Copies what the copies still refer to. */
static void finish_copies(Copier *c) {
    while (c->open_count > 0) {
        V v = c->open[--c->open_count];
        switch (kind_of(v)) {
            case T_ITEMS: for (int64_t i = 0; i < A(v)->size; i++) ITEMS(A(v))[i] = copied(c, ITEMS(A(v))[i]); break;
            case T_RESULT: ((Result *) v)->value = copied(c, ((Result *) v)->value); break;
            case T_CELL: ((Cell *) v)->r = copied(c, ((Cell *) v)->r); break;
            default: {
                const TypeInfo *type = &TYPES[v->tag >> 8];
                for (int i = 0; i < type->count; i++) {
                    if (type->fields[i] != 'R') continue;
                    V *field = (V *) ((char *) v + type->offsets[i]);
                    *field = copied(c, *field);
                }
            }
        }
    }
    free(c->keys);
    free(c->values);
    free(c->open);
}

static void wait_for(Task *task) {
    lock(&task_lock);
    while (!task->done) wait_signal(&task_done, &task_lock);
    unlock(&task_lock);
}
static int is_cancelled(Task *task) { return __atomic_load_n(&task->cancelled, __ATOMIC_RELAXED); }
static void cancel_from(int first) {
    for (int i = first; i < task_count; i++) __atomic_store_n(&tasks[i].cancelled, 1, __ATOMIC_RELAXED);
}

/* Gives back the memory of a task that has ended, apart from the result. */
static void settle_memory(Task *task) {
    V *references;
    char *scalars;
    size_t count, size;
    task_globals(&references, &count, &scalars, &size);
    memset(references, 0, count * sizeof(V));
    memset(awaited, 0, sizeof awaited);
    problem = task->result;
    if (task->failed || is_int(problem) || (uintptr_t) problem - (uintptr_t) heap >= page_top << PAGE_BITS) {
        release(heap, (page_limit + 1) << PAGE_BITS);
        page_top = 0;
    } else if (page_top > 1024) {
        collect();
        for (size_t i = 0; i < page_top;) {
            size_t end = i;
            while (end < page_top && pages[end].kind == P_FREE) end++;
            if (end > i) decommit(heap + (i << PAGE_BITS), (end - i) << PAGE_BITS);
            i = end + 1;
        }
    }
    problem = NULL;
    release(pages, page_limit * sizeof(Page));
    release(marks, page_limit * sizeof(Marks));
    free(work);
    save_memory(&task->memory);
}

__attribute__((noinline)) static void run_task(Task *task) {
    V *references;
    char *scalars;
    size_t count, size;
    task_globals(&references, &count, &scalars, &size);
    memcpy(references, task->references, count * sizeof(V));
    memcpy(scalars, task->scalars, size);
    free(task->references);
    free(task->scalars);
    load_memory(&task->memory);
    current = task;
    stop = &task->cancelled;
    quiet = 0;
    Frame frame;
    frame.outer = NULL;
    frames = &frame;
    if (CATCH(&frame)) {
        Caught *error = (Caught *) problem;
        task->length = error->message->length;
        task->message = checked_memory(malloc((size_t) task->length + 1));
        memcpy(task->message, error->message->p, (size_t) task->length);
        task->place = (int) error->place;
        task->failed = 1;
    } else {
        V function = task->function;
        task->result = ((V (*)(V)) TYPES[function->tag >> 8].body)(function);
    }
    frames = NULL;
}

static void run_worker(void) {
    char here;
    use_stack(&here);
    for (;;) {
        lock(&task_lock);
        while (taken == task_count) wait_signal(&task_started, &task_lock);
        Task *task = &tasks[taken++];
        unlock(&task_lock);
        run_task(task);
        settle_memory(task);
        lock(&task_lock);
        task->done = 1;
        signal_all(&task_done);
        unlock(&task_lock);
    }
}

static int processors(void);
/* How many tasks may run at once: LUNET_TASKS, or one for each processor and at least 4. */
static int worker_limit(void) {
    const char *given = getenv("LUNET_TASKS");
    if (given == NULL || *given == 0) {
        int all = processors();
        return all < 4 ? 4 : all > MAX_TASKS ? MAX_TASKS : all;
    }
    char *end;
    long limit = strtol(given, &end, 10);
    if (*end != 0 || limit < 1 || limit > MAX_TASKS) fail("LUNET_TASKS must be a number from 1 to %d", MAX_TASKS);
    return (int) limit;
}
static V rt_start(V function) {
    if (current != NULL) fail("Nested async is not supported");
    if (task_count >= MAX_TASKS) fail("Task limit exceeded (%d)", MAX_TASKS);
    Task *task = &tasks[task_count];
    task->h.tag = T_TASK;
    V *references;
    char *scalars;
    size_t count, size;
    task_globals(&references, &count, &scalars, &size);
    task->references = checked_memory(malloc(count * sizeof(V)));
    task->scalars = checked_memory(malloc(size));
    memcpy(task->scalars, scalars, size);
    Copier copier = {.from = (uintptr_t) heap, .size = page_top << PAGE_BITS};
    // the new heap is filled from here; nothing may be collected in it as long as only the copier knows its objects
    static Memory mine, blank;
    save_memory(&mine);
    load_memory(&blank);
    start_memory();
    threshold = NO_COLLECTION;
    task->function = copied(&copier, function);
    for (size_t i = 0; i < count; i++) task->references[i] = copied(&copier, references[i]);
    finish_copies(&copier);
    threshold = allocated > LEAST ? allocated : LEAST;
    save_memory(&task->memory);
    load_memory(&mine);
    lock(&task_lock);
    task_count++;
    signal_all(&task_started);
    unlock(&task_lock);
    static int limit = 0;
    if (limit == 0) limit = worker_limit();
    if (workers < limit) {
        Thread thread;
        if (start_thread(&thread, run_worker)) workers++;
        else if (workers == 0) { fputs("Lunet: Cannot start a thread\n", stderr); _Exit(1); }
    }
    return &task->h;
}
static Task *as_task(V v) {
    if (tag_of(v) != T_TASK) fail("Expected Task");
    return (Task *) v;
}
COLD __attribute__((noreturn)) static void raise_from(Task *task) {
    place = task->place;
    fail_text(new_string(task->message, task->length, -1));
}
static V rt_await(V v) {
    Task *task = as_task(v);
    __atomic_store_n(&task->observed, 1, __ATOMIC_RELAXED);
    wait_for(task);
    if (task->failed) raise_from(task);
    V *known = &awaited[task - tasks];
    if (*known == NULL) {
        Copier copier = {.from = (uintptr_t) task->memory.heap, .size = task->memory.page_top << PAGE_BITS};
        uint64_t before = threshold;
        threshold = NO_COLLECTION;
        V result = copied(&copier, task->result);
        finish_copies(&copier);
        threshold = before;
        *known = result;
    }
    return *known;
}
static void rt_cancel(V v) { __atomic_store_n(&as_task(v)->cancelled, 1, __ATOMIC_RELAXED); }
static int32_t rt_taskCount(void) { return current != NULL ? 0 : task_count; }
/* Waits for the tasks from the given one on. The first failure that nobody has seen stops the others. */
static void rt_joinTasks(int32_t first, int32_t failing) {
    // tasks start none themselves, so a scope in one has none to wait for
    if (current != NULL) return;
    Task *bad = NULL;
    if (failing) cancel_from(first);
    for (int i = first; i < task_count; i++) {
        Task *task = &tasks[i];
        int observed = __atomic_exchange_n(&task->observed, 1, __ATOMIC_RELAXED);
        wait_for(task);
        if (!task->failed || failing || observed || is_cancelled(task)) continue;
        if (bad == NULL) bad = task;
        // without a look at the cancellation the others might never end
        if (!LUNET_POLLED) break;
        cancel_from(i + 1);
    }
    if (bad != NULL) raise_from(bad);
}
INLINE void rt_poll(int at) { if (UNLIKELY(__atomic_load_n(stop, __ATOMIC_RELAXED)) && quiet == 0) fail_at(at, "Task cancelled"); }
INLINE void rt_quiet(int32_t change) { quiet += change; }

static void program(void);
__attribute__((noinline)) static void run_with_tasks(void) {
    Frame frame;
    frame.outer = NULL;
    frames = &frame;
    if (CATCH(&frame)) {
        frames = NULL;
        cancel_from(0);
        if (LUNET_POLLED) for (int i = 0; i < task_count; i++) wait_for(&tasks[i]);
        raise_error(problem);
    }
    program();
    rt_joinTasks(0, 0);
    frames = NULL;
}
#endif

/* ---- starting ---- */

static void program(void);
static int argument_count;
#ifdef _WIN32
static wchar_t **arguments;
#else
static char **arguments;
#endif
static V nat_io_args(void) {
    Array *out = new_items(argument_count - 1);
    for (int i = 1; i < argument_count; i++) {
#ifdef _WIN32
        ITEMS(out)[i - 1] = &narrow(arguments[i], (int) wcslen(arguments[i]))->h;
#else
        ITEMS(out)[i - 1] = text(arguments[i]);
#endif
    }
    return &out->h;
}

/* ---- other programs ---- */

static int allow_run;
#ifdef _WIN32
/* one argument as the usual rules for command lines take it apart again */
static void put_argument(Buffer *line, String *argument) {
    int quote = argument->length == 0;
    for (int64_t i = 0; i < argument->length; i++) {
        char c = argument->p[i];
        if (c == ' ' || c == '\t' || c == '\n' || c == '\v' || c == '"') quote = 1;
    }
    if (line->length > 0) put(line, " ", 1);
    if (!quote) { put(line, argument->p, argument->length); return; }
    put(line, "\"", 1);
    int64_t slashes = 0;
    for (int64_t i = 0; i < argument->length; i++) {
        char c = argument->p[i];
        if (c == '"') for (int64_t k = 0; k <= slashes; k++) put(line, "\\", 1);
        slashes = c == '\\' ? slashes + 1 : 0;
        put(line, &c, 1);
    }
    for (int64_t k = 0; k < slashes; k++) put(line, "\\", 1);
    put(line, "\"", 1);
}
#endif
static Array *command_of(V command) {
    Array *words = array(command);
    if (words->size == 0) fail("run needs a program");
    return words;
}
/* Starts a program with this one's own input and output, or with three files in their place. */
#ifdef _WIN32
typedef HANDLE Child, Channel;
static int start_program(Array *words, Channel *files, Child *child) {
    Buffer *line = (Buffer *) rt_buffer();
    /* the program itself is only found with the separators of Windows */
    String *name = string(element(words, 0));
    name = new_string(name->p, name->length, -1);
    for (int64_t i = 0; i < name->length; i++) if (name->p[i] == '/') ((char *) name->p)[i] = '\\';
    put_argument(line, name);
    for (int64_t i = 1; i < words->size; i++) put_argument(line, string(element(words, i)));
    STARTUPINFOW start = {.cb = sizeof start};
    if (files != NULL) {
        start.dwFlags = STARTF_USESTDHANDLES;
        start.hStdInput = files[0];
        start.hStdOutput = files[1];
        start.hStdError = files[2];
        for (int i = 0; i < 3; i++) SetHandleInformation(files[i], HANDLE_FLAG_INHERIT, HANDLE_FLAG_INHERIT);
    }
    PROCESS_INFORMATION process;
    int good = CreateProcessW(NULL, wide(new_string(line->p, line->length, -1), NULL), NULL, NULL, TRUE, 0, NULL, NULL, &start, &process);
    if (files != NULL) for (int i = 0; i < 3; i++) SetHandleInformation(files[i], HANDLE_FLAG_INHERIT, 0);
    if (!good) return 0;
    CloseHandle(process.hThread);
    *child = process.hProcess;
    return 1;
}
#else
typedef pid_t Child;
typedef int Channel;
static int start_program(Array *words, Channel *files, Child *child) {
    char **values = calloc((size_t) words->size + 1, sizeof(char *));
    if (values == NULL) fail("Out of memory");
    for (int64_t i = 0; i < words->size; i++) {
        String *word = string(element(words, i));
        values[i] = strndup(word->p, (size_t) word->length);
    }
    /* the pipe closes by itself when the program starts, and brings a byte when it does not */
    int ends[2], good = 0;
    if (pipe(ends) == 0) {
        fcntl(ends[0], F_SETFD, FD_CLOEXEC);
        fcntl(ends[1], F_SETFD, FD_CLOEXEC);
        *child = fork();
        if (*child == 0) {
            if (files != NULL) for (int i = 0; i < 3; i++) dup2(files[i], i);
            execvp(values[0], values);
            (void) !write(ends[1], "x", 1);
            _exit(127);
        }
        close(ends[1]);
        char failed;
        if (*child > 0) {
            good = read(ends[0], &failed, 1) <= 0;
            if (!good) waitpid(*child, NULL, 0);
        }
        close(ends[0]);
    }
    for (int64_t i = 0; i < words->size; i++) free(values[i]);
    free(values);
    return good;
}
static int32_t exit_code(int status) { return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status); }
#endif
static V nat_system_run(V command) {
    if (!allow_run) fail("Running programs is off; " LEAVE " with --allow-run");
    Array *words = command_of(command);
    flush();
    Child child;
    if (!start_program(words, NULL, &child)) return box(-1);
#ifdef _WIN32
    DWORD code = 1;
    WaitForSingleObject(child, INFINITE);
    GetExitCodeProcess(child, &code);
    CloseHandle(child);
    return box((int32_t) code);
#else
    int status = 0;
    waitpid(child, &status, 0);
    return box(exit_code(status));
#endif
}

/* ---- other programs whose output is wanted ----
 * Each gets files for its input, output and errors, since pipes would have to be read all the while. */
typedef struct {
    Child child;
    Channel files[3];
    int64_t index;
    double end;
} Running;
static double seconds_now(void) {
#ifdef _WIN32
    return (double) GetTickCount64() / 1000;
#else
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (double) now.tv_sec + (double) now.tv_nsec / 1e9;
#endif
}
/* A file without a name that others can find; it is gone when nobody uses it any more. */
static int open_channel(Channel *file) {
#ifdef _WIN32
    wchar_t folder[MAX_PATH + 1], path[MAX_PATH + 1];
    if (!GetTempPathW(MAX_PATH + 1, folder) || !GetTempFileNameW(folder, L"lun", 0, path)) return 0;
    *file = CreateFileW(path, GENERIC_READ | GENERIC_WRITE | DELETE, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, NULL, CREATE_ALWAYS,
        FILE_ATTRIBUTE_TEMPORARY | FILE_FLAG_DELETE_ON_CLOSE, NULL);
    return *file != INVALID_HANDLE_VALUE;
#else
    char path[] = "/tmp/lunet-XXXXXX";
    *file = mkstemp(path);
    if (*file < 0) return 0;
    unlink(path);
    fcntl(*file, F_SETFD, FD_CLOEXEC);
    return 1;
#endif
}
static void close_channel(Channel file) {
#ifdef _WIN32
    CloseHandle(file);
#else
    close(file);
#endif
}
static int fill_channel(Channel file, String *content) {
#ifdef _WIN32
    DWORD written;
    return WriteFile(file, content->p, (DWORD) content->length, &written, NULL) && written == (DWORD) content->length
        && SetFilePointer(file, 0, NULL, FILE_BEGIN) == 0;
#else
    for (int64_t done = 0; done < content->length;) {
        ssize_t count = write(file, content->p + done, (size_t) (content->length - done));
        if (count <= 0) return 0;
        done += count;
    }
    return lseek(file, 0, SEEK_SET) == 0;
#endif
}
static int too_long(Channel file) {
#ifdef _WIN32
    LARGE_INTEGER size;
    return GetFileSizeEx(file, &size) && size.QuadPart > MAX_INPUT;
#else
    struct stat about;
    return fstat(file, &about) == 0 && about.st_size > MAX_INPUT;
#endif
}
/* The text in it, or NULL when that is too long. */
static String *channel_text(Channel file) {
    String *s = new_string(NULL, MAX_INPUT + 1, -1);
    int64_t length = 0;
#ifdef _WIN32
    SetFilePointer(file, 0, NULL, FILE_BEGIN);
    for (DWORD count; length <= MAX_INPUT && ReadFile(file, (char *) s->p + length, (DWORD) (MAX_INPUT + 1 - length), &count, NULL) && count > 0;) length += count;
#else
    lseek(file, 0, SEEK_SET);
    for (ssize_t count; length <= MAX_INPUT && (count = read(file, (char *) s->p + length, (size_t) (MAX_INPUT + 1 - length))) > 0;) length += count;
#endif
    return length > MAX_INPUT ? NULL : new_string(s->p, length, -1);
}
/* Whether the program has ended by itself. */
static int has_ended(Child child, int32_t *code) {
#ifdef _WIN32
    if (WaitForSingleObject(child, 0) != WAIT_OBJECT_0) return 0;
    DWORD value = 1;
    GetExitCodeProcess(child, &value);
    *code = (int32_t) value;
    return 1;
#else
    int status = 0;
    if (waitpid(child, &status, WNOHANG) == 0) return 0;
    *code = exit_code(status);
    return 1;
#endif
}
static void end_program(Child child) {
#ifdef _WIN32
    TerminateProcess(child, 1);
    WaitForSingleObject(child, INFINITE);
#else
    kill(child, SIGKILL);
    waitpid(child, NULL, 0);
#endif
}
static int processors(void) {
#ifdef _WIN32
    SYSTEM_INFO info;
    GetSystemInfo(&info);
    return (int) info.dwNumberOfProcessors;
#else
    return (int) sysconf(_SC_NPROCESSORS_ONLN);
#endif
}
/* Runs the programs, `together` of them at a time, and gives the exit code, the output and the errors of each.
 * One that prints too much is ended, with -3 and no text. */
static V nat_system_capture(V commands, V inputs, V together, V seconds) {
    if (!allow_run) fail("Running programs is off; " LEAVE " with --allow-run");
    Array *all = array(commands), *given = array(inputs);
    if (given->size != 0 && given->size != all->size) fail("capture needs one input for each command");
    for (int64_t i = 0; i < all->size; i++) command_of(element(all, i));
    int limit = I(together) > 0 ? I(together) : processors() / 2;
    limit = limit < 1 ? 1 : limit > 64 ? 64 : limit;
    flush();
    Array *results = new_items(all->size);
    Running running[64];
    int count = 0;
    int64_t next = 0;
    while (next < all->size || count > 0) {
        while (next < all->size && count < limit) {
            Running *slot = &running[count];
            int open = 0;
            while (open < 3 && open_channel(&slot->files[open])) open++;
            if (open < 3 || (given->size > 0 && !fill_channel(slot->files[0], string(element(given, next))))) {
                for (int i = 0; i < count; i++) end_program(running[i].child);
                fail("Cannot make a temporary file");
            }
            slot->index = next++;
            slot->end = seconds_now() + I(seconds);
            if (start_program(A(element(all, slot->index)), slot->files, &slot->child)) { count++; continue; }
            for (int i = 0; i < 3; i++) close_channel(slot->files[i]);
            Array *result = new_items(3);
            ITEMS(results)[slot->index] = &result->h;
            ITEMS(result)[0] = text("-1");
            ITEMS(result)[1] = ITEMS(result)[2] = text("");
        }
        if (count == 0) continue;
#ifdef _WIN32
        HANDLE children[64];
        for (int i = 0; i < count; i++) children[i] = running[i].child;
        WaitForMultipleObjects((DWORD) count, children, FALSE, 50);
#else
        usleep(1000);
#endif
        for (int i = 0; i < count; i++) {
            Running *slot = &running[i];
            int32_t code = -2;
            if (!has_ended(slot->child, &code)) {
                int much = too_long(slot->files[1]) || too_long(slot->files[2]);
                if (!much && (I(seconds) <= 0 || seconds_now() < slot->end)) continue;
                end_program(slot->child);
            }
            String *told[2] = {channel_text(slot->files[1]), channel_text(slot->files[2])};
            int much = told[0] == NULL || told[1] == NULL;
            if (much) code = -3;
            char number[16];
            snprintf(number, sizeof number, "%d", code);
            Array *result = new_items(3);
            ITEMS(results)[slot->index] = &result->h;
            ITEMS(result)[0] = text(number);
            for (int k = 0; k < 2; k++) ITEMS(result)[k + 1] = much ? text("") : &told[k]->h;
            for (int k = 0; k < 3; k++) close_channel(slot->files[k]);
#ifdef _WIN32
            CloseHandle(slot->child);
#endif
            running[i--] = running[--count];
        }
    }
    return &results->h;
}
static V nat_system_env(V name) {
    if (!allow_run) fail("The environment is off; " LEAVE " with --allow-run");
#ifdef _WIN32
    wchar_t *key = wide(string(name), NULL);
    DWORD room = GetEnvironmentVariableW(key, NULL, 0);
    if (room == 0) return text("");
    wchar_t *value = calloc(room + 1, sizeof(wchar_t));
    if (value == NULL) fail("Out of memory");
    DWORD length = GetEnvironmentVariableW(key, value, room);
    V result = &narrow(value, (int) length)->h;
    free(value);
    return result;
#else
    const char *value = getenv(new_string(string(name)->p, S(name)->length, -1)->p);
    return text(value == NULL ? "" : value);
#endif
}
static V nat_system_program(void) {
#ifdef _WIN32
    static wchar_t path[32768];
    return &narrow(path, (int) GetModuleFileNameW(NULL, path, 32768))->h;
#else
    static char path[4096];
    ssize_t length = readlink("/proc/self/exe", path, sizeof path - 1);
    return text(length > 0 ? (path[length] = 0, path) : arguments[0]);
#endif
}
static V nat_system_exit(V code) {
    flush();
    fflush(stderr);
    _Exit(I(code));
}

__attribute__((noinline)) static void run(void) {
    char here;
    use_stack(&here);
    start_memory();
    start_text();
#ifdef LUNET_THREADS
    run_with_tasks();
#else
    program();
#endif
    flush();
}
#ifdef _WIN32
int main(void) {
    arguments = CommandLineToArgvW(GetCommandLineW(), &argument_count);
    _setmode(_fileno(stdout), _O_BINARY);
    _setmode(_fileno(stdin), _O_BINARY);
    interactive = _isatty(_fileno(stdout));
    UINT before = GetConsoleOutputCP();
    SetConsoleOutputCP(CP_UTF8);
    SetConsoleCP(CP_UTF8);
    Thread thread;
    if (!start_thread(&thread, run)) { fputs("Lunet: Cannot start\n", stderr); return 1; }
    WaitForSingleObject(thread, INFINITE);
    SetConsoleOutputCP(before);
    return 0;
}
#else
#include <locale.h>
int main(int count, char **values) {
    setlocale(LC_CTYPE, "C.UTF-8");
    argument_count = count;
    arguments = values;
    interactive = isatty(1);
    Thread thread;
    if (!start_thread(&thread, run)) { fputs("Lunet: Cannot start\n", stderr); return 1; }
    pthread_join(thread, NULL);
    return 0;
}
#endif

#ifdef LUNET_MACHINE
#undef TYPES
#undef PLACES
#define TYPES HOST_TYPES
#define PLACES HOST_PLACES
#define mark_globals host_globals
#define program host_program
#endif

/* ---- the program ---- */
