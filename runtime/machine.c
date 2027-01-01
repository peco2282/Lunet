/* Runs the instruction list of a program without a C compiler. It is part of bin/lunet: `lunet --machine` puts it behind
 * lunet.c and the compiler, with OPERATIONS, HELPERS and NATIVES from machine.ln, which also writes what is read here.
 * docs/NATIVE.md tells more. */

#undef TYPES
#undef PLACES
#undef mark_globals
#undef program
#define TYPES types_now
#define PLACES places_now

typedef union { int32_t i; double d; V r; } Slot;
typedef struct {
    const char *name;
    /* the kind of the result, and the banks of the parameters */
    char result, *params;
    int32_t count, ints, doubles, refs, length, guards;
    int32_t *code, *places;
    /* from, to, target and register of every place that takes errors */
    int32_t *handlers;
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
    SITE(site_dot, 2, 1) SITE(site_toArray, 1, 0) SITE(site_cumsum, 1, 0) SITE(site_argmax, 1, 0) SITE(site_argmin, 1, 0)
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

typedef struct { int32_t *i; double *d; V *r; } Banks;
static Slot steps(const Function *function, Banks banks, const int32_t *start, const int32_t *volatile *now);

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
    frames = &frame;
    if (CATCH(&frame)) {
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
    Slot room_[function->refs + function->doubles + function->ints / 2 + 1];
    Banks banks;
    banks.r = (V *) room_;
    banks.d = (double *) room_ + function->refs;
    banks.i = (int32_t *) (banks.d + function->doubles);
    pass(function, banks, from, at);
    return function->guards == 0 ? steps(function, banks, function->code, NULL) : guarded(function, banks);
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
    int32_t *const i = banks.i;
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
                default: FIELD_AT(made, k, int32_t) = i[c[3 + k]];
            }
        }
        r[c[2]] = made;
        NEXT(3 + type->count);
    }
L_SINGLE: r[c[1]] = singles[c[2]]; NEXT(3);
L_GETF: r[c[3]] = FIELD_AT(r[c[4]], c[2], V); NEXT(5);
L_GETFI: i[c[3]] = FIELD_AT(r[c[4]], c[2], int32_t); NEXT(5);
L_GETFD: d[c[3]] = FIELD_AT(r[c[4]], c[2], double); NEXT(5);
L_PUTF: FIELD_AT(r[c[3]], c[2], V) = r[c[4]]; NEXT(5);
L_PUTFI: FIELD_AT(r[c[3]], c[2], int32_t) = i[c[4]]; NEXT(5);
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
    invoke(&functions[0], (Banks) {NULL, NULL, NULL}, NULL);
}
