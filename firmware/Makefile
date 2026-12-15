# Host tests for the firmware's pure-C core. `make test` builds and runs them (gcc, no vendor kit needed).
CC ?= cc
# override: a CFLAGS from the environment must not drop -Werror or the language standard
override CFLAGS += -std=c99 -O2 -Wall -Wextra -Werror -Wno-unused-parameter
CORE := $(wildcard core/*.c)
TESTS := $(patsubst tests/%.c,build/%,$(wildcard tests/test_*.c))

test: $(TESTS) build/test_suota build/test_trial build/test_image.bin build/appcheck.ok
	@set -e; for t in $(TESTS); do ./$$t; done
	./build/test_suota build/test_image.bin
	./build/test_trial
	python3 image/tests/emu/check_spells.py --static

# The update receiver and flash driver of the ring image, against a model of the SPI flash chip (no vendor kit needed).
build/test_suota: image/tests/test_suota.c image/src/pk_suota.c image/src/pk_flash.c image/src/*.h image/tests/stubs/*.h
	@mkdir -p build
	$(CC) $(CFLAGS) -Iimage/tests/stubs -o $@ image/tests/test_suota.c image/src/pk_suota.c image/src/pk_flash.c

build/test_trial: image/tests/test_trial.c image/tests/test_suota.c image/src/pk_trial.c image/src/pk_suota.c image/src/pk_flash.c image/src/*.h image/tests/stubs/*.h
	@mkdir -p build
	$(CC) $(CFLAGS) -Iimage/tests/stubs -o $@ image/tests/test_trial.c image/src/pk_trial.c image/src/pk_suota.c image/src/pk_flash.c

build/test_image.bin: image/tests/make_test_image.py image/tools/build_image.py
	@mkdir -p build
	python3 image/tests/make_test_image.py $@

build/test_%: tests/test_%.c $(CORE) core/*.h tests/check.h
	@mkdir -p build
	$(CC) $(CFLAGS) -o $@ $< $(CORE) -lm

# The application sources (pk_app.c, ring_motion.c) compiled against stand-ins for the vendor kit headers
# (image/tests/stubs_app): a compile check only, nothing is linked or run. The image itself needs the kit.
APPCHECK_FLAGS := -std=gnu99 -Os -fsigned-char -Wall -Wextra -Werror -Wno-unused-parameter \
	-Iimage/tests/stubs_app -Iimage/tests/stubs -Iimage/src -Iimage/src/config -Iimage/src/custom_profile -Icore
build/appcheck.ok: image/src/pk_app.c image/src/ring_motion.c image/src/*.h core/*.h image/tests/stubs_app/*.h
	@mkdir -p build
	$(CC) $(APPCHECK_FLAGS) -c image/src/pk_app.c -o build/pk_app.check.o
	$(CC) $(APPCHECK_FLAGS) -c image/src/ring_motion.c -o build/ring_motion.check.o
	@touch $@

# A size estimate for the Cortex-M0+ (clang -Os, no LTO; the kit's gcc build comes out smaller): code per file and
# the retained data of pk_app.c (section retention_mem_area0). Needs clang and llvm-size; not part of `test`.
size:
	@mkdir -p build/size
	@set -e; for f in image/src/pk_app.c image/src/ring_motion.c core/*.c; do \
	  clang --target=thumbv6m-none-eabi -mcpu=cortex-m0plus -Os -ffunction-sections -fdata-sections -fsigned-char \
	    -std=gnu99 -Wno-everything -isystem image/tests/stubs_arm -Iimage/tests/stubs_app -Iimage/tests/stubs \
	    -Iimage/src -Iimage/src/config -Iimage/src/custom_profile -Icore -c $$f -o build/size/$$(basename $$f .c).o; done
	@llvm-size build/size/*.o
	@llvm-objdump -h build/size/pk_app.o | grep retention_mem_area0

clean:
	rm -rf build

.PHONY: test clean size
