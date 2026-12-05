# C11 port of the search engine. Targets:
#   make test    golden test (1169 requests vs expected.csv) + decoder fuzz + reclamation stress,
#                optimised, then with -fsanitize=address,undefined (and thread for reclamation)
#   make bench   single-thread latency benchmark (-O3 -march=native), see README.md
#   make server  HTTP search node (/v2/hotel/available)
CC      ?= cc
GOLDEN  ?= ../golden
# _POSIX_C_SOURCE: glibc hides posix_memalign, clock_gettime... under -std=c11. On macOS it would hide the
# Darwin extensions the benchmark uses (clock_gettime_nsec_np, QoS classes): _DARWIN_C_SOURCE brings them back.
WARN     = -std=c11 -D_POSIX_C_SOURCE=200809L $(if $(filter Darwin,$(shell uname -s)),-D_DARWIN_C_SOURCE) -Wall -Wextra -Wpedantic -Wshadow -Wconversion -Wno-sign-conversion
# -march=native: the host CPU (Apple clang on arm64 maps it to the host core, e.g. apple-m3)
OPT      = -O3 -march=native -DNDEBUG
SAN      = -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=all -fno-omit-frame-pointer
TSAN     = -O1 -g -fsanitize=thread
LDLIBS   = -lpthread

CORE     = src/codec.c src/catalog.c src/search.c
HDRS     = src/zcbe.h src/golden.h

all: build/test_golden build/bench build/server

build:
	mkdir -p build

build/%: src/%.c $(CORE) src/golden.c $(HDRS) | build
	$(CC) $(WARN) $(OPT) -o $@ $< $(CORE) src/golden.c $(LDLIBS)

build/san_%: src/%.c $(CORE) src/golden.c $(HDRS) | build
	$(CC) $(WARN) $(SAN) -o $@ $< $(CORE) src/golden.c $(LDLIBS)

build/tsan_%: src/%.c $(CORE) src/golden.c $(HDRS) | build
	$(CC) $(WARN) $(TSAN) -o $@ $< $(CORE) src/golden.c $(LDLIBS)

TESTS = build/test_golden build/test_fuzz build/test_reclaim \
        build/san_test_golden build/san_test_fuzz build/san_test_reclaim build/tsan_test_reclaim

test: $(TESTS)
	./build/test_golden $(GOLDEN)
	./build/test_fuzz $(GOLDEN) 20000
	./build/test_reclaim $(GOLDEN) 2
	@echo "--- sanitizers: address, undefined"
	./build/san_test_golden $(GOLDEN)
	./build/san_test_fuzz $(GOLDEN) 5000
	./build/san_test_reclaim $(GOLDEN) 2
	@echo "--- sanitizer: thread (publication and reclamation)"
	./build/tsan_test_reclaim $(GOLDEN) 2

bench: build/bench
	@echo "uptime: $$(uptime)"
	@echo "cc: $$($(CC) --version | head -1); flags: $(OPT)"
	./build/bench $(GOLDEN)
	@echo "uptime: $$(uptime)"

server: build/server

clean:
	rm -rf build

loc:
	@for f in src/*.c src/*.h; do printf "%-20s %5d lines %5d code\n" $$f $$(wc -l < $$f) $$(grep -cvE '^\s*$$|^\s*(//|/\*|\*)' $$f); done

.PHONY: all test bench server clean loc
