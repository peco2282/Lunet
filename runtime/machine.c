/* Runs the instruction list of a program without a C compiler. It is part of bin/lunet: `lunet --machine` puts it behind
 * lunet.c and the compiler, with OPERATIONS, HELPERS and NATIVES from machine.ln, which also writes what is read here.
 * docs/NATIVE.md tells more. */

#undef TYPES
#undef PLACES
#undef mark_globals
#undef program
#define TYPES types_now
#define PLACES places_now

typedef union { int64_t i; double d; V r; } Slot;
typedef struct {
    const char *name;
    /* the kind of the result, and the banks of the parameters */
    char result, *params;
    int32_t count, ints, doubles, refs, length, guards;
    int32_t *code, *places;
    /* from, to, target and register of every place that takes errors */
    int32_t *handlers;
    /* for --profile and --debug: the file, and the marks of the statements with the variables seen there (Code.marks) */
    const char *file;
    int32_t *marks, mark_count;
    char **names;
} Function;
typedef struct Test {
    char kind;
    struct Test *inner, *failure;
    /* for objects: whether a type belongs to the declaration */
    char *types;
} Test;
typedef struct { const char *name; int values, numbers; void *run; } Operation;
typedef struct { const Operation *operation; int32_t at[3], numbers[3]; } Use;
typedef struct { const char *name; int count; void *run; } Native;
#define NO_VALUE -1

static Function *functions;
static int32_t type_count, function_count, global_count, reference_count;
static int32_t *type_bodies, *methods;
/* whether objects of a type hold no pointers */
static char *plain_types;
static V *constants, *singles;
static double *numbers;
static Test *tests_;
static Use *uses;
static const Native **natives;
static const char **global_names;
static int32_t *global_at;
static String **texts;

/* ---- global variables: the references apart, since the collector looks at them ---- */
static LOCAL V *references;
static LOCAL Slot *scalars;
static LOCAL char *ready;
static size_t scalar_size(void) { return (size_t) (global_count + 1) * (sizeof(Slot) + 1); }
static void *room(size_t count, size_t size) {
    void *result = calloc(count + 1, size);
    if (result == NULL) { fputs("Lunet: Out of memory\n", stderr); _Exit(1); }
    return result;
}
static void make_globals(void) {
    if (references != NULL) return;
    references = room((size_t) reference_count, sizeof(V));
    scalars = room(scalar_size(), 1);
    ready = (char *) (scalars + global_count + 1);
}
static void task_globals(V **to, size_t *count, char **rest, size_t *size) {
    make_globals();
    *to = references;
    *count = (size_t) reference_count;
    *rest = (char *) scalars;
    *size = scalar_size();
}
static void mark_globals(void) {
    host_globals();
    if (references != NULL) mark_words(references, references + reference_count);
}

/* ---- types, operations ---- */

static int matches(const Test *test, V v) {
    switch (test->kind) {
        case 'I': return is_int(v);
        case 'D': return tag_of(v) == T_DOUBLE;
        case 'B': return tag_of(v) == T_BOOL;
        case 'S': return tag_of(v) == T_STRING;
        case 'U': return tag_of(v) == T_UNIT;
        case 'G': return tag_of(v) == T_RANGE;
        case 'T': return tag_of(v) == T_TASK;
        case '*': return v != NOTHING;
        case 'N': return kind_of(v) == T_OBJECT && test->types[v->tag >> 8];
        case '?': return v == NOTHING || matches(test->inner, v);
        case 'A': {
            if (!is_array(v)) return 0;
            int64_t count = A(v)->h.tag != T_ITEMS && A(v)->size > 1 ? 1 : A(v)->size;
            for (int64_t i = 0; i < count; i++) if (!matches(test->inner, element(A(v), i))) return 0;
            return 1;
        }
        default: {
            if (tag_of(v) != T_RESULT) return 0;
            Result *result = (Result *) v;
            return matches(result->success ? test->inner : test->failure, result->value);
        }
    }
}

#define SITE(name, values, numbers) {#name, values, numbers, (void *) name},
static const Operation OPERATIONS_[] = {
    SITE(rt_elementwise, 2, 1) SITE(site_negate, 1, 0) SITE(site_not, 1, 0) SITE(site_number, 1, 1) SITE(site_flatten, 1, 1)
    SITE(site_reshape, 2, 1) SITE(site_axes, 2, 0) SITE(site_permute, 2, 0) SITE(site_putAxes, 3, 1) SITE(site_aggregate, 2, 3) SITE(site_select, 2, 1) SITE(site_column, 2, 0) SITE(site_transpose, 1, 0)
    SITE(site_slice, 3, 0) SITE(site_reverse, 1, 0) SITE(site_distinct, 1, 0) SITE(site_sorted, 1, 0) SITE(site_joinStrings, 2, 0)
    SITE(site_split, 2, 0) SITE(site_repeat, 2, 0) SITE(site_removePrefix, 2, 0) SITE(site_removeSuffix, 2, 0) SITE(site_trim, 1, 0)
    SITE(site_lowercase, 1, 0) SITE(site_uppercase, 1, 0) SITE(site_chars, 1, 0) SITE(site_mean, 1, 0) SITE(site_matmul, 2, 1)
    SITE(site_dot, 2, 1) SITE(site_matvec, 2, 1) SITE(site_vecmat, 2, 1) SITE(site_toArray, 1, 0) SITE(site_cumsum, 1, 0) SITE(site_argmax, 1, 0) SITE(site_argmin, 1, 0)
    SITE(site_toInt, 1, 0) SITE(site_toDouble, 1, 0) SITE(site_toIntOrNull, 1, 0) SITE(site_toDoubleOrNull, 1, 0)
    SITE(site_product, 1, 1) SITE(site_pow, 2, 0) SITE(site_format, 2, 0) SITE(site_columns, 2, 0) SITE(site_take, 2, 0)
    SITE(site_drop, 2, 0) SITE(site_join, 2, 0) SITE(site_pick, 2, 0) SITE(site_count, 1, 1) SITE(site_put, 3, 2)
    SITE(site_sortedBy, 2, 0) SITE(site_find, 2, 0) SITE(site_reversedText, 1, 0)
    {NULL, 0, 0, NULL}};
#define NAMED(name) {#name, name},
static const struct { const char *name; int32_t value; } NAMED_NUMBERS[] = {
    NAMED(N_abs) NAMED(N_sqrt) NAMED(N_exp) NAMED(N_log) NAMED(N_sin) NAMED(N_cos) NAMED(N_toInt) NAMED(N_floor) NAMED(N_ceil)
    NAMED(N_round) NAMED(N_toDouble) NAMED(G_sum) NAMED(G_mean) NAMED(G_min) NAMED(G_max) NAMED(G_variance) NAMED(G_std)
    NAMED(G_median) NAMED(G_product) NAMED(G_argmax) NAMED(G_argmin) NAMED(G_cumsum) {NULL, 0}};

static V operate(const Use *use, const V *r, const int32_t *at) {
#define GIVEN(k) (use->at[k] == NO_VALUE ? NULL : r[at[use->at[k]]])
    const int32_t *n = use->numbers;
    void *run = use->operation->run;
    V a = GIVEN(0);
    switch (use->operation->values * 4 + use->operation->numbers) {
        case 4: return ((V (*)(V)) run)(a);
        case 5: return ((V (*)(V, int32_t)) run)(a, n[0]);
        case 8: return ((V (*)(V, V)) run)(a, GIVEN(1));
        case 9: return ((V (*)(V, V, int32_t)) run)(a, GIVEN(1), n[0]);
        case 11: return ((V (*)(V, V, int, int, int)) run)(a, GIVEN(1), n[0], n[1], n[2]);
        case 12: return ((V (*)(V, V, V)) run)(a, GIVEN(1), GIVEN(2));
        case 13: return ((V (*)(V, V, V, int)) run)(a, GIVEN(1), GIVEN(2), n[0]);
        default: return ((V (*)(V, V, V, int, int)) run)(a, GIVEN(1), GIVEN(2), n[0], n[1]);
    }
}

static const Native NATIVES_[] = {NATIVES {NULL, 0, NULL}};
static V call_native(const Native *native, const V *r, const int32_t *at) {
    void *run = native->run;
    switch (native->count) {
        case 0: return ((V (*)(void)) run)();
        case 1: return ((V (*)(V)) run)(r[at[0]]);
        case 2: return ((V (*)(V, V)) run)(r[at[0]], r[at[1]]);
        case 3: return ((V (*)(V, V, V)) run)(r[at[0]], r[at[1]], r[at[2]]);
        case 4: return ((V (*)(V, V, V, V)) run)(r[at[0]], r[at[1]], r[at[2]], r[at[3]]);
        default: return ((V (*)(V, V, V, V, V, V)) run)(r[at[0]], r[at[1]], r[at[2]], r[at[3]], r[at[4]], r[at[5]]);
    }
}

/* ---- running ---- */

/* The instructions whose register bank depends on the program are replaced by these when it is read. */
enum { OPERATIONS OP_CALLI, OP_CALLD, OP_CALLVI, OP_CALLVD, OP_GETFI, OP_GETFD, OP_PUTFI, OP_PUTFD, OP_GGETI, OP_GGETD, OP_GPUTI, OP_GPUTD,
    OP_RETI, OP_RETD, OP_HELPER };

typedef struct { int64_t *i; double *d; V *r; } Banks;
static Slot steps(const Function *function, Banks banks, const int32_t *start, const int32_t *volatile *now);

/* ---- tracing: the profiler of `lunet --profile` and the debugger of `lunet --debug` ----
 * Both compile a MARK at the start of every statement; without them nothing here runs. */
static int tracing; /* 0: none, 1: profile, 2: debug */
typedef struct { const Function *function, *caller; int32_t line, caller_line; double entered; int outermost; } Trace;
static Trace *traces;
static int trace_depth, trace_room;
static const Function *now_function;
static int32_t now_line;
static double last_time, trace_start;
typedef struct { double *time; int32_t *hits, lines; double inside; int64_t calls; int active; } Profile;
static Profile *profiles;

static void more_lines(Profile *profile, int32_t line) {
    if (line < profile->lines) return;
    int32_t lines = profile->lines ? profile->lines : 64;
    while (lines <= line) lines *= 2;
    double *time = room((size_t) lines, sizeof(double));
    int32_t *hits = room((size_t) lines, sizeof(int32_t));
    if (profile->lines) {
        memcpy(time, profile->time, (size_t) profile->lines * sizeof(double));
        memcpy(hits, profile->hits, (size_t) profile->lines * sizeof(int32_t));
    }
    profile->time = time;
    profile->hits = hits;
    profile->lines = lines;
}
/* The time since the last mark belongs to the line marked last. */
static void attribute(double t) {
    if (now_function != NULL) {
        Profile *profile = &profiles[now_function - functions];
        more_lines(profile, now_line);
        profile->time[now_line] += t - last_time;
    }
    last_time = t;
}
static void trace_enter(const Function *function) {
    if (trace_depth == trace_room) {
        trace_room = trace_room ? trace_room * 2 : 1024;
        Trace *more = room((size_t) trace_room, sizeof(Trace));
        if (trace_depth) memcpy(more, traces, (size_t) trace_depth * sizeof(Trace));
        traces = more;
    }
    Trace *trace = &traces[trace_depth++];
    *trace = (Trace) {function, now_function, 0, now_line, 0, 0};
    if (tracing == 1) {
        Profile *profile = &profiles[function - functions];
        profile->calls++;
        if (profile->active++ == 0) {
            trace->outermost = 1;
            trace->entered = now();
        }
    }
}
static void trace_leave(void) {
    if (trace_depth == 0) return;
    Trace *trace = &traces[--trace_depth];
    if (tracing == 1) {
        double t = now();
        attribute(t);
        Profile *profile = &profiles[trace->function - functions];
        profile->active--;
        if (trace->outermost) profile->inside += t - trace->entered;
    }
    now_function = trace->caller;
    now_line = trace->caller_line;
}

static int by_time(const void *a, const void *b) {
    double x = *(const double *) a, y = *(const double *) b;
    return x < y ? 1 : x > y ? -1 : 0;
}
static const char *short_name(const char *file) {
    const char *slash = strrchr(file, '/'), *back = strrchr(file, '\\');
    if (back != NULL && (slash == NULL || back > slash)) slash = back;
    return slash == NULL ? file : slash + 1;
}
/* Prints the lines and the functions that took the most time, on standard error. */
static void trace_report(void) {
    if (tracing != 1 || profiles == NULL) return;
    double total = now() - trace_start;
    attribute(now());
    tracing = 0;
    flush();
    int32_t count = 0;
    for (int32_t f = 0; f < function_count; f++) {
        for (int32_t line = 0; line < profiles[f].lines; line++) if (profiles[f].hits[line] > 0) count++;
    }
    // time, function, line: sorted by time
    double (*rows)[3] = room((size_t) count + 1, sizeof(double[3]));
    int32_t at = 0;
    for (int32_t f = 0; f < function_count; f++) {
        for (int32_t line = 0; line < profiles[f].lines; line++) {
            if (profiles[f].hits[line] > 0) { rows[at][0] = profiles[f].time[line]; rows[at][1] = f; rows[at][2] = line; at++; }
        }
    }
    qsort(rows, (size_t) count, sizeof(double[3]), by_time);
    fprintf(stderr, "\nProfile: %.3f s in all. The lines that took the most time, with how often they ran:\n", total / 1000.0);
    fprintf(stderr, "%10s %6s %11s  %s\n", "seconds", "share", "times", "line");
    for (int32_t i = 0; i < count && i < 30; i++) {
        const Function *f = &functions[(int32_t) rows[i][1]];
        int32_t line = (int32_t) rows[i][2];
        fprintf(stderr, "%10.3f %5.1f%% %11d  %s:%d in %s\n", rows[i][0] / 1000.0, total > 0 ? rows[i][0] * 100.0 / total : 0.0,
            profiles[f - functions].hits[line], short_name(f->file), line, f->name);
    }
    count = 0;
    for (int32_t f = 0; f < function_count; f++) if (profiles[f].calls > 0) count++;
    double (*calls)[2] = room((size_t) count + 1, sizeof(double[2]));
    at = 0;
    for (int32_t f = 0; f < function_count; f++) if (profiles[f].calls > 0) { calls[at][0] = profiles[f].inside; calls[at][1] = f; at++; }
    qsort(calls, (size_t) count, sizeof(double[2]), by_time);
    fprintf(stderr, "\nThe functions that took the most time, including what they called:\n");
    fprintf(stderr, "%10s %6s %11s  %s\n", "seconds", "share", "calls", "function");
    for (int32_t i = 0; i < count && i < 20; i++) {
        const Function *f = &functions[(int32_t) calls[i][1]];
        fprintf(stderr, "%10.3f %5.1f%% %11lld  %s (%s)\n", calls[i][0] / 1000.0, total > 0 ? calls[i][0] * 100.0 / total : 0.0,
            (long long) profiles[f - functions].calls, f->name, short_name(f->file));
    }
    fflush(stderr);
}

/* ---- the debugger ---- */
static int step_mode; /* 0: run, 1: stop at the next statement, 2: next (same depth or above), 3: finish (above) */
static int stop_depth;
typedef struct { char file[256]; int32_t line; } Breakpoint;
static Breakpoint breakpoints[64];
static int breakpoint_count;
static char last_command[512] = "s";
/* the lines of one source file */
static char **source_lines;
static int32_t source_count;
static char source_name[1024];

static int breaks_at(const Function *function, int32_t line) {
    for (int i = 0; i < breakpoint_count; i++) {
        if (breakpoints[i].line != line) continue;
        if (breakpoints[i].file[0] == 0) return 1;
        size_t length = strlen(function->file), wanted = strlen(breakpoints[i].file);
        if (length < wanted || strcmp(function->file + length - wanted, breakpoints[i].file)) continue;
        if (length == wanted || function->file[length - wanted - 1] == '/' || function->file[length - wanted - 1] == '\\') return 1;
    }
    return 0;
}
static void load_source(const char *file) {
    if (strcmp(source_name, file) == 0) return;
    snprintf(source_name, sizeof source_name, "%s", file);
    source_count = 0;
    FILE *in = fopen(file, "rb");
    if (in == NULL) return;
    size_t size = 0, capacity = 1 << 16;
    char *bytes = malloc(capacity);
    for (size_t read; bytes != NULL && (read = fread(bytes + size, 1, capacity - size, in)) > 0;) {
        size += read;
        if (size == capacity) bytes = realloc(bytes, capacity *= 2);
    }
    fclose(in);
    if (bytes == NULL) return;
    int32_t lines = 1;
    for (size_t i = 0; i < size; i++) if (bytes[i] == '\n') lines++;
    source_lines = room((size_t) lines + 1, sizeof(char *));
    source_lines[0] = "";
    char *start = bytes;
    for (size_t i = 0; i <= size; i++) {
        if (i == size && start == bytes + size) break;
        if (i == size || bytes[i] == '\n') {
            if (i > 0 && i < size && bytes[i - 1] == '\r') bytes[i - 1] = 0;
            if (i < size) bytes[i] = 0;
            source_lines[++source_count] = start;
            start = bytes + i + 1;
        }
    }
}
static void show_source(const Function *function, int32_t line, int around) {
    load_source(function->file);
    for (int32_t k = line - around; k <= line + around; k++) {
        if (k < 1 || k > source_count) continue;
        fprintf(stderr, "%s%5d  %s\n", k == line ? ">" : " ", k, source_lines[k]);
    }
}
static void show_value(char kind, V v) {
    if (kind == 'I') { fprintf(stderr, "%d", rt_unboxInt(v)); return; }
    if (kind == 'B') { fputs(rt_unboxInt(v) ? "true" : "false", stderr); return; }
    if (kind == 'D') { String *s = S(rt_showDouble(rt_unboxDouble(v))); fprintf(stderr, "%.*s", (int) s->length, s->p); return; }
    if (v == NOTHING) { fputs("null", stderr); return; }
    String *s = S(rt_show(v));
    int quoted = tag_of(v) == T_STRING;
    fprintf(stderr, quoted ? "\"%.*s\"" : "%.*s", (int) s->length, s->p);
}
/* A local variable at the mark: kind, register and whether a cell holds it. */
static void show_local(const Function *function, const int32_t *entry, Banks banks) {
    char kind = (char) entry[1];
    int32_t at = entry[2];
    fprintf(stderr, "  %s = ", function->names[entry[0]]);
    if (banks.r == NULL && banks.i == NULL && banks.d == NULL) { fputs("(not available here)\n", stderr); return; }
    if (entry[3]) {
        V cell = banks.r[at];
        if (kind == 'I' || kind == 'B') show_value(kind, rt_boxInt(rt_cellInt(cell)));
        else if (kind == 'D') show_value('D', rt_boxDouble(rt_cellDouble(cell)));
        else show_value('R', rt_cellValue(cell));
    } else if (kind == 'I' || kind == 'B') show_value(kind, rt_boxInt(banks.i[at]));
    else if (kind == 'D') show_value('D', rt_boxDouble(banks.d[at]));
    else show_value('R', banks.r[at]);
    fputc('\n', stderr);
}
static int show_global(const char *name) {
    for (int32_t k = 0; k < global_count; k++) {
        if (strcmp(global_names[k], name)) continue;
        fprintf(stderr, "  %s = ", name);
        if (!ready[k]) fputs("(not yet given a value)", stderr);
        else if (global_at[k] >= 0) show_value('R', references[global_at[k]]);
        else if (global_at[k] == -1) show_value('I', rt_boxInt(scalars[k].i));
        else show_value('D', rt_boxDouble(scalars[k].d));
        fputc('\n', stderr);
        return 1;
    }
    return 0;
}
/* The variables of the mark at pc: all of them, or the named one. */
static void show_variables(const Function *function, int32_t pc, Banks banks, const char *name) {
    const int32_t *entry = function->marks, *end = function->marks + function->mark_count;
    while (entry < end && entry[0] != pc) entry += 3 + 4 * entry[2];
    int found = 0;
    if (entry < end) {
        for (int32_t k = 0; k < entry[2]; k++) {
            const int32_t *variable = entry + 3 + 4 * k;
            if (name == NULL || strcmp(function->names[variable[0]], name) == 0) { show_local(function, variable, banks); found = 1; }
        }
    }
    if (name != NULL && !found) found = show_global(name);
    if (name != NULL && !found) fprintf(stderr, "  No variable named %s here\n", name);
    if (name == NULL && !found) fputs("  (no local variables here)\n", stderr);
}
static void show_frames(void) {
    for (int i = trace_depth - 1; i >= 0; i--) {
        const Function *f = traces[i].function;
        fprintf(stderr, "  #%d %s:%d in %s\n", trace_depth - 1 - i, short_name(f->file), traces[i].line, f->name);
    }
}
static void debugger_help(void) {
    fputs("  c / continue         run until a breakpoint\n"
          "  s / step             run to the next statement, into calls\n"
          "  n / next             run to the next statement in this function\n"
          "  f / finish           run until this function returns\n"
          "  b [file:]line        stop at that line (b 12, b other.ln:5)\n"
          "  d number             delete that breakpoint; b alone lists them\n"
          "  p [name]             print the local variables, or one variable (globals too)\n"
          "  bt                   the functions that are running, innermost first\n"
          "  l                    the source around this line\n"
          "  q                    stop the program\n"
          "  an empty line repeats the last command\n", stderr);
}
/* Stops at a statement and reads commands until one lets the program go on. */
static void console(const Function *function, int32_t line, int32_t pc, Banks banks) {
    flush();
    fprintf(stderr, "\n%s:%d in %s\n", short_name(function->file), line, function->name);
    show_source(function, line, 0);
    for (;;) {
        char input[512];
        fputs("(lunet) ", stderr);
        fflush(stderr);
        if (fgets(input, sizeof input, stdin) == NULL) { step_mode = 0; return; }
        char *end = input + strlen(input);
        while (end > input && (end[-1] == '\n' || end[-1] == '\r' || end[-1] == ' ')) *--end = 0;
        char *start = input;
        while (*start == ' ') start++;
        if (*start == 0) start = last_command; else snprintf(last_command, sizeof last_command, "%s", start);
        char word[32] = "", *rest = start;
        int n = 0;
        while (*rest && *rest != ' ' && n < 31) word[n++] = *rest++;
        word[n] = 0;
        while (*rest == ' ') rest++;
        if (!strcmp(word, "c") || !strcmp(word, "continue")) { step_mode = 0; return; }
        if (!strcmp(word, "s") || !strcmp(word, "step")) { step_mode = 1; return; }
        if (!strcmp(word, "n") || !strcmp(word, "next")) { step_mode = 2; stop_depth = trace_depth; return; }
        if (!strcmp(word, "f") || !strcmp(word, "finish")) { step_mode = 3; stop_depth = trace_depth; return; }
        if (!strcmp(word, "q") || !strcmp(word, "quit")) { flush(); fputs("Stopped\n", stderr); fflush(stderr); _Exit(0); }
        if (!strcmp(word, "h") || !strcmp(word, "help") || !strcmp(word, "?")) { debugger_help(); continue; }
        if (!strcmp(word, "bt") || !strcmp(word, "where")) { show_frames(); continue; }
        if (!strcmp(word, "l") || !strcmp(word, "list")) { show_source(function, line, 4); continue; }
        if (!strcmp(word, "p") || !strcmp(word, "print")) { show_variables(function, pc, banks, *rest ? rest : NULL); continue; }
        if (!strcmp(word, "b") || !strcmp(word, "break")) {
            if (*rest == 0) {
                for (int i = 0; i < breakpoint_count; i++) {
                    if (breakpoints[i].line > 0) fprintf(stderr, "  %d: %s%s%d\n", i + 1, breakpoints[i].file, breakpoints[i].file[0] ? ":" : "", breakpoints[i].line);
                }
                continue;
            }
            if (breakpoint_count == 64) { fputs("  Too many breakpoints\n", stderr); continue; }
            Breakpoint *b = &breakpoints[breakpoint_count];
            char *colon = strrchr(rest, ':');
            b->file[0] = 0;
            if (colon != NULL) { snprintf(b->file, sizeof b->file, "%.*s", (int) (colon - rest), rest); rest = colon + 1; }
            b->line = atoi(rest);
            if (b->line <= 0) { fputs("  Write the line number: b 12 or b other.ln:5\n", stderr); continue; }
            breakpoint_count++;
            fprintf(stderr, "  Breakpoint %d at %s%s%d\n", breakpoint_count, b->file, b->file[0] ? ":" : "", b->line);
            continue;
        }
        if (!strcmp(word, "d") || !strcmp(word, "delete")) {
            int k = atoi(rest);
            if (k < 1 || k > breakpoint_count) { fputs("  Name the breakpoint by its number\n", stderr); continue; }
            breakpoints[k - 1].line = -1;
            continue;
        }
        fprintf(stderr, "  Unknown command: %s (h for help)\n", word);
    }
}
/* What a MARK does while tracing. */
__attribute__((noinline)) static void marked(const Function *function, int32_t line, int32_t pc, Banks banks) {
    if (tracing == 1) {
        double t = now();
        attribute(t);
        now_function = function;
        now_line = line;
        Profile *profile = &profiles[function - functions];
        more_lines(profile, line);
        profile->hits[line]++;
        return;
    }
    now_function = function;
    now_line = line;
    if (trace_depth > 0) traces[trace_depth - 1].line = line;
    if (step_mode == 1 || (step_mode == 2 && trace_depth <= stop_depth) || (step_mode == 3 && trace_depth < stop_depth)
            || breaks_at(function, line)) {
        console(function, line, pc, banks);
    }
}
/* An error that nothing catches, under the debugger: a last look before the program ends. */
static void trace_failed(void) {
    if (tracing != 2 || now_function == NULL) return;
    tracing = 0;
    fputs("The program stops here; you can still look around (bt, p, q).\n", stderr);
    console(now_function, now_line, -1, (Banks) {NULL, NULL, NULL});
}
static void start_tracing(int mode) {
    tracing = mode;
    if (mode == 0) return;
    profiles = room((size_t) function_count, sizeof(Profile));
    trace_start = last_time = now();
    if (mode == 2) {
        step_mode = 1;
        fputs("Lunet debugger. The program stops before its first statement; h lists the commands.\n", stderr);
    }
}

/* Takes the arguments out of the registers of the caller. */
INLINE void pass(const Function *function, Banks to, Banks from, const int32_t *at) {
    int32_t i = 0, d = 0, r = 0;
    for (int32_t k = 0; k < function->count; k++) {
        switch (function->params[k]) {
            case 'i': to.i[i++] = from.i[at[k]]; break;
            case 'd': to.d[d++] = from.d[at[k]]; break;
            default: to.r[r++] = from.r[at[k]];
        }
    }
}
__attribute__((noinline)) static Slot guarded(const Function *function, Banks banks) {
    const int32_t *volatile now = function->code;
    const int32_t *volatile start = function->code;
    Frame frame;
    frame.outer = frames;
    frame.trace = trace_depth;
    frames = &frame;
    if (CATCH(&frame)) {
        trace_depth = frame.trace;
        if (tracing) now_function = function;
        int32_t at = (int32_t) (now - function->code), k = 0;
        const int32_t *handlers = function->handlers;
        while (k < function->guards && !(at >= handlers[4 * k] && at < handlers[4 * k + 1])) k++;
        if (k == function->guards) {
            frames = frame.outer;
            raise_error(problem);
        }
        banks.r[handlers[4 * k + 3]] = problem;
        start = function->code + handlers[4 * k + 2];
    }
    Slot result = steps(function, banks, start, &now);
    frames = frame.outer;
    return result;
}
__attribute__((noinline)) static Slot invoke(const Function *function, Banks from, const int32_t *at) {
    if (UNLIKELY(stack_now() < stack_end)) too_deep(function->places[0]);
    Slot room_[function->refs + function->doubles + function->ints + 1];
    Banks banks;
    banks.r = (V *) room_;
    banks.d = (double *) room_ + function->refs;
    banks.i = (int64_t *) (banks.d + function->doubles);
    pass(function, banks, from, at);
    if (LIKELY(!tracing)) return function->guards == 0 ? steps(function, banks, function->code, NULL) : guarded(function, banks);
    trace_enter(function);
    Slot result = function->guards == 0 ? steps(function, banks, function->code, NULL) : guarded(function, banks);
    trace_leave();
    return result;
}
/* What the runtime calls for a function value. */
static const int32_t IN_ORDER[] = {0, 1};
static V enter0(V self) { return invoke(&functions[type_bodies[self->tag >> 8]], (Banks) {NULL, NULL, &self}, IN_ORDER).r; }
static V enter1(V self, V a) {
    V given[] = {self, a};
    return invoke(&functions[type_bodies[self->tag >> 8]], (Banks) {NULL, NULL, given}, IN_ORDER).r;
}

#define FIELD_AT(object, field, type) (*(type *) ((char *) (object) + 8 + 8 * (size_t) (field)))

__attribute__((noinline)) static Slot steps(const Function *function, Banks banks, const int32_t *start, const int32_t *volatile *now) {
    static const void *const LABELS[] = {LABELS_OF_OPERATIONS &&L_CALLI, &&L_CALLD, &&L_CALLVI, &&L_CALLVD, &&L_GETFI, &&L_GETFD, &&L_PUTFI,
        &&L_PUTFD, &&L_GGETI, &&L_GGETD, &&L_GPUTI, &&L_GPUTD, &&L_RETI, &&L_RETD, LABELS_OF_HELPERS};
    int64_t *const i = banks.i;
    double *const d = banks.d;
    V *const r = banks.r;
    const int32_t *c = start, *const code = function->code, *const places = function->places;
    Slot result;
#define NEXT(size) do { c += (size); goto *LABELS[*c]; } while (0)
#define JUMP(target) do { c = code + (target); goto *LABELS[*c]; } while (0)
#define HERE do { place = places[c - code]; if (now != NULL) *now = c; } while (0)
#define WHEN(test, at) do { if (test) JUMP(c[at]); NEXT((at) + 1); } while (0)
    NEXT(0);
L_ICONST: i[c[1]] = c[2]; NEXT(3);
L_LCONST: i[c[1]] = (int64_t) ((uint64_t) (uint32_t) c[3] << 32 | (uint32_t) c[2]); NEXT(4);
L_DCONST: d[c[1]] = numbers[c[2]]; NEXT(3);
L_STR: r[c[1]] = constants[c[2]]; NEXT(3);
L_NULL: r[c[1]] = NOTHING; NEXT(2);
L_UNIT: r[c[1]] = &UNIT_; NEXT(2);
L_IMOV: i[c[1]] = i[c[2]]; NEXT(3);
L_DMOV: d[c[1]] = d[c[2]]; NEXT(3);
L_RMOV: r[c[1]] = r[c[2]]; NEXT(3);
L_IADD: if (UNLIKELY(__builtin_add_overflow(i[c[2]], i[c[3]], &result.i))) goto overflow; i[c[1]] = result.i; NEXT(4);
L_ISUB: if (UNLIKELY(__builtin_sub_overflow(i[c[2]], i[c[3]], &result.i))) goto overflow; i[c[1]] = result.i; NEXT(4);
L_IMUL: if (UNLIKELY(__builtin_mul_overflow(i[c[2]], i[c[3]], &result.i))) goto overflow; i[c[1]] = result.i; NEXT(4);
L_IDIV: HERE; i[c[1]] = rt_divide(i[c[2]], i[c[3]]); NEXT(4);
L_IREM: HERE; i[c[1]] = rt_remainder(i[c[2]], i[c[3]]); NEXT(4);
L_IINC: i[c[1]]++; NEXT(2);
L_DADD: d[c[1]] = d[c[2]] + d[c[3]]; NEXT(4);
L_DSUB: d[c[1]] = d[c[2]] - d[c[3]]; NEXT(4);
L_DMUL: d[c[1]] = d[c[2]] * d[c[3]]; NEXT(4);
L_DDIV: if (UNLIKELY(d[c[3]] == 0)) { HERE; fail("Division by zero"); } d[c[1]] = d[c[2]] / d[c[3]]; NEXT(4);
L_DREM: if (UNLIKELY(d[c[3]] == 0)) { HERE; fail("Remainder by zero"); } d[c[1]] = fmod(d[c[2]], d[c[3]]); NEXT(4);
L_DNEG: d[c[1]] = -d[c[2]]; NEXT(3);
L_DCHK: L_DFIN:
    if (UNLIKELY(!(fabs(d[c[2]]) <= DBL_MAX))) { HERE; fail("Double overflow"); }
    d[c[1]] = *c == OP_DCHK ? d[c[2]] + 0.0 : d[c[2]];
    NEXT(3);
L_I2D: d[c[1]] = i[c[2]]; NEXT(3);
L_JMP: JUMP(c[1]);
L_JEQ: WHEN(i[c[1]] == i[c[2]], 3);
L_JNE: WHEN(i[c[1]] != i[c[2]], 3);
L_JLT: WHEN(i[c[1]] < i[c[2]], 3);
L_JLE: WHEN(i[c[1]] <= i[c[2]], 3);
L_JGT: WHEN(i[c[1]] > i[c[2]], 3);
L_JGE: WHEN(i[c[1]] >= i[c[2]], 3);
L_DJEQ: WHEN(d[c[1]] == d[c[2]], 3);
L_DJNE: WHEN(d[c[1]] != d[c[2]], 3);
L_DJLT: WHEN(d[c[1]] < d[c[2]], 3);
L_DJLE: WHEN(d[c[1]] <= d[c[2]], 3);
L_DJGT: WHEN(d[c[1]] > d[c[2]], 3);
L_DJGE: WHEN(d[c[1]] >= d[c[2]], 3);
L_JT: WHEN(i[c[1]], 2);
L_JF: WHEN(!i[c[1]], 2);
L_JNULL: WHEN(r[c[1]] == NOTHING, 2);
L_JNN: WHEN(r[c[1]] != NOTHING, 2);
#define CALLING(to, part) { const Function *f = &functions[c[1]]; HERE; to[c[2]] = invoke(f, banks, c + 3).part; NEXT(3 + f->count); }
L_CALL: CALLING(r, r)
L_CALLI: CALLING(i, i)
L_CALLD: CALLING(d, d)
#define SELECTING(to, part) { HERE; V self = r[c[3]]; \
    int32_t at = kind_of(self) == T_OBJECT ? methods[(size_t) c[1] * (size_t) type_count + (self->tag >> 8)] : -1; \
    if (UNLIKELY(at < 0)) fail("Method does not belong to receiver"); \
    const Function *f = &functions[at]; to[c[2]] = invoke(f, banks, c + 3).part; NEXT(3 + f->count); }
L_CALLV: SELECTING(r, r)
L_CALLVI: SELECTING(i, i)
L_CALLVD: SELECTING(d, d)
L_CALLC: {
        HERE;
        V self = r[c[2]];
        body_of(self, c[3], place);
        // the operands are the function value, their count and the rest; the callee gets them in one row
        int32_t at[c[3] + 1];
        at[0] = c[2];
        memcpy(at + 1, c + 4, (size_t) c[3] * sizeof(int32_t));
        r[c[1]] = invoke(&functions[type_bodies[self->tag >> 8]], banks, at).r;
        NEXT(4 + c[3]);
    }
L_NEW: {
        const TypeInfo *type = &types_now[c[1]];
        V made = allocate((size_t) type->size, plain_types[c[1]]);
        made->tag = OBJECT_TAG(c[1]);
        for (int32_t k = 0; k < type->count; k++) {
            switch (type->fields[k]) {
                case 'R': FIELD_AT(made, k, V) = r[c[3 + k]]; break;
                case 'D': FIELD_AT(made, k, double) = d[c[3 + k]]; break;
                default: FIELD_AT(made, k, int64_t) = i[c[3 + k]];
            }
        }
        r[c[2]] = made;
        NEXT(3 + type->count);
    }
L_SINGLE: r[c[1]] = singles[c[2]]; NEXT(3);
L_GETF: r[c[3]] = FIELD_AT(r[c[4]], c[2], V); NEXT(5);
L_GETFI: i[c[3]] = FIELD_AT(r[c[4]], c[2], int64_t); NEXT(5);
L_GETFD: d[c[3]] = FIELD_AT(r[c[4]], c[2], double); NEXT(5);
L_PUTF: FIELD_AT(r[c[3]], c[2], V) = r[c[4]]; NEXT(5);
L_PUTFI: FIELD_AT(r[c[3]], c[2], int64_t) = i[c[4]]; NEXT(5);
L_PUTFD: FIELD_AT(r[c[3]], c[2], double) = d[c[4]]; NEXT(5);
L_TAG: i[c[1]] = types_now[r[c[2]]->tag >> 8].tag; NEXT(3);
L_GGET: r[c[2]] = references[global_at[c[1]]]; NEXT(3);
L_GGETI: i[c[2]] = scalars[c[1]].i; NEXT(3);
L_GGETD: d[c[2]] = scalars[c[1]].d; NEXT(3);
L_GPUT: references[global_at[c[1]]] = r[c[2]]; ready[c[1]] = 1; NEXT(3);
L_GPUTI: scalars[c[1]].i = i[c[2]]; ready[c[1]] = 1; NEXT(3);
L_GPUTD: scalars[c[1]].d = d[c[2]]; ready[c[1]] = 1; NEXT(3);
L_GCHK: if (UNLIKELY(!ready[c[1]])) { HERE; fail("Variable is not initialized: %s", global_names[c[1]]); } NEXT(2);
L_RT: __builtin_unreachable();
L_NATIVE: HERE; r[c[1]] = call_native(natives[c[2]], r, c + 4); NEXT(4 + c[3]);
L_EVAL: HERE; r[c[1]] = operate(&uses[c[2]], r, c + 4); NEXT(4 + c[3]);
L_PRINT: HERE; print(r[c[1]]); NEXT(2);
L_IS: i[c[1]] = matches(&tests_[c[3]], r[c[2]]); NEXT(4);
L_RET: result.r = r[c[1]]; return result;
L_RETI: result.i = i[c[1]]; return result;
L_RETD: result.d = d[c[1]]; return result;
L_FAIL: HERE; fail_text(texts[c[1]]);
L_THROW: HERE; raise_error(r[c[1]]);
L_MARK: if (UNLIKELY(tracing)) marked(function, c[1], (int32_t) (c - code), banks); NEXT(2);
    HELPERS
overflow:
    HERE;
    overflow_at(place);
}

/* ---- reading ---- */

static char *input, *input_end;
COLD __attribute__((noreturn)) static void bad_input(const char *what) {
    fprintf(stderr, "Lunet: Cannot run the instructions: %s\n", what);
    _Exit(1);
}
static int32_t number(void) {
    char *end;
    if (input >= input_end) bad_input("they end too early");
    long value = strtol(input, &end, 10);
    if (end == input) bad_input("expected a number");
    input = end;
    return (int32_t) value;
}
/* `length:bytes` */
static char *word(int64_t *length) {
    int32_t size = number();
    if (*input++ != ':' || size < 0 || size > input_end - input) bad_input("expected a text");
    char *result = room((size_t) size, 1);
    memcpy(result, input, (size_t) size);
    input += size;
    if (length != NULL) *length = size;
    return result;
}
static int32_t *some(int32_t count) {
    int32_t *result = room((size_t) count, sizeof(int32_t));
    for (int32_t k = 0; k < count; k++) result[k] = number();
    return result;
}
/* Objects outside the heap are never collected, moved or copied. */
static String *lasting_text(int64_t points) {
    int64_t length;
    char *bytes = word(&length);
    String *result = room(1, sizeof(String));
    *result = (String) {{T_STRING}, bytes, length, points, NULL};
    return result;
}
static int bank(int kind) { return kind == 'I' || kind == 'B' ? 1 : kind == 'D' ? 2 : 0; }

static void read_types(void) {
    type_count = number();
    TypeInfo *types = room((size_t) type_count, sizeof(TypeInfo));
    type_bodies = room((size_t) type_count, sizeof(int32_t));
    singles = room((size_t) type_count, sizeof(V));
    plain_types = room((size_t) type_count, 1);
    for (int32_t k = 0; k < type_count; k++) {
        TypeInfo *type = &types[k];
        type->name = word(NULL);
        type->kind = number();
        type->tag = number();
        type->arity = number();
        type_bodies[k] = number();
        type->identity = number();
        int64_t count;
        type->fields = word(&count);
        type->count = (int32_t) count;
        type->size = 8 + 8 * type->count;
        plain_types[k] = strchr(type->fields, 'R') == NULL;
        int32_t *offsets = room((size_t) count, sizeof(int32_t));
        for (int32_t n = 0; n < count; n++) offsets[n] = 8 + 8 * n;
        type->offsets = offsets;
        // the runtime itself only calls function values with at most one argument
        type->body = type_bodies[k] < 0 ? NULL : type->arity == 0 ? (void *) enter0 : (void *) enter1;
        if (count == 0) {
            singles[k] = room(1, sizeof(Obj));
            singles[k]->tag = OBJECT_TAG(k);
        }
    }
    types_now = types;
}
static void read_tests(void) {
    int32_t count = number();
    tests_ = room((size_t) count, sizeof(Test));
    for (int32_t k = 0; k < count; k++) {
        for (Test *test = &tests_[k];; test = test->inner) {
            test->kind = (char) number();
            int32_t other = number(), members = number();
            if (test->kind == 'E') test->failure = &tests_[other];
            if (test->kind == 'N') test->types = room((size_t) type_count, 1);
            while (members-- > 0) test->types[number()] = 1;
            if (!number()) break;
            test->inner = room(1, sizeof(Test));
        }
    }
}
static void read_uses(void) {
    int32_t count = number();
    uses = room((size_t) count, sizeof(Use));
    for (int32_t k = 0; k < count; k++) {
        Use *use = &uses[k];
        char *name = word(NULL);
        const Operation *operation = OPERATIONS_;
        while (operation->name != NULL && strcmp(operation->name, name)) operation++;
        if (operation->name == NULL) bad_input(name);
        use->operation = operation;
        for (int n = 0; n < operation->values + operation->numbers; n++) {
            char *given = word(NULL);
            int32_t value = NO_VALUE;
            if (strcmp(given, "NULL") && strcmp(given, "null")) {
                int named = 0;
                while (NAMED_NUMBERS[named].name != NULL && strcmp(NAMED_NUMBERS[named].name, given)) named++;
                value = NAMED_NUMBERS[named].name != NULL ? NAMED_NUMBERS[named].value : atoi(given + (*given == '$'));
            }
            if (n < operation->values) use->at[n] = value; else use->numbers[n - operation->values] = value;
        }
        free(name);
    }
}
static void read_functions(const char *kinds) {
    function_count = number();
    functions = room((size_t) function_count, sizeof(Function));
    for (int32_t k = 0; k < function_count; k++) {
        Function *f = &functions[k];
        f->result = (char) number();
        int64_t count;
        f->params = word(&count);
        f->count = (int32_t) count;
        f->ints = number();
        f->doubles = number();
        f->refs = number();
        f->length = number();
        f->code = some(f->length);
        // where the position of a mistake changes
        f->places = room((size_t) f->length, sizeof(int32_t));
        int32_t changes = number(), from = 0, now = 0;
        while (changes-- > 0) {
            int32_t at = number();
            while (from < at) f->places[from++] = now;
            now = number();
        }
        while (from < f->length) f->places[from++] = now;
        f->guards = number();
        f->handlers = some(4 * f->guards);
        f->name = word(NULL);
        f->file = word(NULL);
        f->mark_count = number();
        f->marks = some(f->mark_count);
        int32_t names = number();
        f->names = room((size_t) names, sizeof(char *));
        for (int32_t n = 0; n < names; n++) f->names[n] = word(NULL);
    }
    // the specialized instructions; `starts` says where each instruction begins
    for (int32_t k = 0; k < function_count; k++) {
        Function *f = &functions[k];
        int32_t *starts = some(number());
        for (int32_t n = 0; starts[n] != -1; n++) {
            int32_t *c = f->code + starts[n];
            switch (*c) {
                case OP_CALL: { int b = bank(functions[c[1]].result); if (b) *c = b == 1 ? OP_CALLI : OP_CALLD; break; }
                case OP_CALLV: { int b = bank(c[1] < 0 ? 'R' : kinds[c[1]]); if (b) *c = b == 1 ? OP_CALLVI : OP_CALLVD; break; }
                case OP_GETF: { int b = bank(types_now[c[1]].fields[c[2]]); if (b) *c = b == 1 ? OP_GETFI : OP_GETFD; break; }
                case OP_PUTF: { int b = bank(types_now[c[1]].fields[c[2]]); if (b) *c = b == 1 ? OP_PUTFI : OP_PUTFD; break; }
                case OP_GGET: { int b = bank(global_at[c[1]] >= 0 ? 'R' : global_at[c[1]] == -1 ? 'I' : 'D'); if (b) *c = b == 1 ? OP_GGETI : OP_GGETD; break; }
                case OP_GPUT: { int b = bank(global_at[c[1]] >= 0 ? 'R' : global_at[c[1]] == -1 ? 'I' : 'D'); if (b) *c = b == 1 ? OP_GPUTI : OP_GPUTD; break; }
                case OP_RET: { int b = bank(f->result); if (b) *c = b == 1 ? OP_RETI : OP_RETD; break; }
                case OP_RT: *c = OP_HELPER + c[1]; break;
                default: break;
            }
        }
        free(starts);
    }
}
static void read_program(String *path) {
    FILE *file = open_file(&path->h, "rb");
    if (file == NULL) bad_input("the file is not there");
    size_t size = 0, capacity = 1 << 20;
    char *bytes = malloc(capacity);
    for (size_t count; bytes != NULL && (count = fread(bytes + size, 1, capacity - size, file)) > 0;) {
        size += count;
        if (size == capacity) bytes = realloc(bytes, capacity *= 2);
    }
    fclose(file);
    if (bytes == NULL) bad_input("they are too long");
    bytes[size == capacity ? size - 1 : size] = 0;
    input = bytes;
    input_end = bytes + size;
    size_t mark = strlen(INSTRUCTIONS);
    if (size < mark || memcmp(bytes, INSTRUCTIONS, mark) != 0 || bytes[mark] != '\n' && bytes[mark] != '\r') {
        bad_input(size > 6 && memcmp(bytes, "lunet-", 6) == 0
            ? "another version of lunet wrote them; build the program again" : "lunet --build did not write this file");
    }
    input += mark;
    polled = number();
    int32_t count = number();
    texts = room((size_t) count, sizeof(String *));
    constants = (V *) texts;
    for (int32_t k = 0; k < count; k++) { int32_t points = number(); texts[k] = lasting_text(points); }
    count = number();
    numbers = room((size_t) count, sizeof(double));
    for (int32_t k = 0; k < count; k++) { char *digits_ = word(NULL); numbers[k] = strtod(digits_, NULL); free(digits_); }
    global_count = number();
    global_at = room((size_t) global_count, sizeof(int32_t));
    global_names = room((size_t) global_count, sizeof(char *));
    for (int32_t k = 0; k < global_count; k++) {
        int b = bank(number());
        global_at[k] = b == 0 ? reference_count++ : -b;
        global_names[k] = word(NULL);
    }
    read_types();
    int32_t selectors = number();
    char *kinds = room((size_t) selectors, 1);
    methods = room((size_t) selectors * (size_t) type_count, sizeof(int32_t));
    for (int32_t k = 0; k < selectors; k++) {
        kinds[k] = (char) number();
        int32_t *row = methods + (size_t) k * (size_t) type_count;
        for (int32_t n = 0; n < type_count; n++) row[n] = -1;
        for (int32_t known = number(); known > 0; known--) { int32_t type = number(); row[type] = number(); }
    }
    read_tests();
    read_uses();
    count = number();
    natives = room((size_t) count, sizeof(Native *));
    for (int32_t k = 0; k < count; k++) {
        char *name = word(NULL);
        const Native *native = NATIVES_;
        while (native->name != NULL && strcmp(native->name, name)) native++;
        if (native->name == NULL) bad_input(name);
        natives[k] = native;
    }
    read_functions(kinds);
    count = number();
    const char **places = room((size_t) count, sizeof(char *));
    for (int32_t k = 0; k < count; k++) places[k] = word(NULL);
    places_now = places;
    free(bytes);
}

static String *argument_text(int i) {
#ifdef _WIN32
    return narrow(arguments[i], (int) wcslen(arguments[i]));
#else
    return S(text(arguments[i]));
#endif
}
/* `lunet --instructions <permissions> <file> [arguments...]` runs what lunet has written to that file, now or with --build.
 * The permissions are two digits, for files and for other programs. */
__attribute__((noinline)) static void program(void) {
    if (argument_count < 4) { host_program(); return; }
    String *first = argument_text(1), *expected = S(text("--instructions"));
    if (!same_text(first, expected)) { host_program(); return; }
    String *permissions = argument_text(2);
    allow_files = permissions->length > 0 && permissions->p[0] == '1';
    allow_run = permissions->length > 1 && permissions->p[1] == '1';
    read_program(argument_text(3));
    arguments += 3;
    argument_count -= 3;
    make_globals();
    start_tracing(permissions->length > 2 ? permissions->p[2] - '0' : 0);
    invoke(&functions[0], (Banks) {NULL, NULL, NULL}, NULL);
    trace_report();
}
