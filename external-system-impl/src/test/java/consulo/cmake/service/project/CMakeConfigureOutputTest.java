package consulo.cmake.service.project;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The cache variables read from the output of a failed configure; the outputs are those of cmake 4.5.
 */
public class CMakeConfigureOutputTest {
    @TempDir
    Path myTempDir;

    private static final String PLATFORM_LISTS = """
        cmake_minimum_required(VERSION 3.5)
        project(LinuxFsNotifier C)

        if(TARGET_X64)
            set(FILE_NAME "fsnotifier64")
        elseif(TARGET_ARM64)
            set(FILE_NAME "fsnotifier-aarch64")
        elseif(TARGET_RISCV64)
            set(FILE_NAME "fsnotifier-riscv64")
        else()
            message(FATAL_ERROR "Unsupported platform")
        endif()
        """;

    private static final String PLATFORM_OUTPUT = """
        -- Configuring incomplete, errors occurred!
        CMake Error at CMakeLists.txt:11 (message):
          Unsupported platform
        """;

    @Test
    public void testElseOfChain() throws Exception {
        write(PLATFORM_LISTS);
        assertEquals(List.of(on("TARGET_X64"), on("TARGET_ARM64"), on("TARGET_RISCV64")), suggestions(PLATFORM_OUTPUT, Map.of()));
    }

    @Test
    public void testErrorLocation() throws Exception {
        write(PLATFORM_LISTS);
        CMakeConfigureOutput.Result result = CMakeConfigureOutput.read(PLATFORM_OUTPUT, myTempDir.toFile(), Map.of());
        assertEquals(new File(myTempDir.toFile(), "CMakeLists.txt"), result.file());
        assertEquals(11, result.line());
    }

    /**
     * A variable given already is not what is missing.
     */
    @Test
    public void testGivenVariableNotSuggested() throws Exception {
        write(PLATFORM_LISTS);
        assertEquals(List.of(on("TARGET_ARM64"), on("TARGET_RISCV64")), suggestions(PLATFORM_OUTPUT, Map.of("TARGET_X64", "ON")));
    }

    @Test
    public void testNegatedCondition() throws Exception {
        write("""
            project(p C)
            if(NOT WITH_SDK) # the SDK is required
              message(FATAL_ERROR "WITH_SDK is required")
            endif()
            """);
        assertEquals(List.of(on("WITH_SDK")), suggestions("CMake Error at CMakeLists.txt:3 (message):\n  WITH_SDK is required\n", Map.of()));
    }

    /**
     * The blocks closed above the error, and a branch which tests more than a lone variable, are not its guard.
     */
    @Test
    public void testNestedBlockAndComplexCondition() throws Exception {
        write("""
            if(A)
              if(B)
                set(X 1)
              endif()
            elseif(C AND D)
              set(X 2)
            else()
              message(FATAL_ERROR "nothing")
            endif()
            """);
        assertEquals(List.of(on("A")), suggestions("CMake Error at CMakeLists.txt:8 (message):\n  nothing\n", Map.of()));
    }

    /**
     * An error in a positive branch is what the project wants, so there is nothing to change.
     */
    @Test
    public void testPositiveBranch() throws Exception {
        write("""
            if(LEGACY)
              message(FATAL_ERROR "LEGACY is gone")
            endif()
            """);
        assertEquals(List.of(), suggestions("CMake Error at CMakeLists.txt:2 (message):\n  LEGACY is gone\n", Map.of()));
    }

    @Test
    public void testPackageConfigNotFound() {
        String output = """
            CMake Error at CMakeLists.txt:3 (find_package):
              By not providing "FindFooBarLib.cmake" in CMAKE_MODULE_PATH this project
              has asked CMake to find a package configuration file provided by
              "FooBarLib", but CMake did not find one.

              Could not find a package configuration file provided by "FooBarLib" with
              any of the following names:

                FooBarLibConfig.cmake
                foobarlib-config.cmake

              Add the installation prefix of "FooBarLib" to CMAKE_PREFIX_PATH or set
              "FooBarLib_DIR" to a directory containing one of the above files.  If
              "FooBarLib" provides a separate development package or SDK, be sure it has
              been installed.
            """;
        assertEquals(List.of(path("FooBarLib_DIR")), suggestions(output, Map.of()));
    }

    /**
     * The error of a find module is raised in a module of CMake, whose if() chains are no business of the project.
     */
    @Test
    public void testFindModuleMissing() {
        String output = """
            CMake Error at /usr/share/cmake/Modules/FindPackageHandleStandardArgs.cmake:290 (message):
              Could NOT find JPEG (missing: JPEG_LIBRARY JPEG_INCLUDE_DIR)
            Call Stack (most recent call first):
              /usr/share/cmake/Modules/FindPackageHandleStandardArgs.cmake:654 (_FPHSA_FAILURE_MESSAGE)
              /usr/share/cmake/Modules/FindJPEG.cmake:139 (find_package_handle_standard_args)
              CMakeLists.txt:3 (find_package)
            """;
        assertEquals(List.of(path("JPEG_LIBRARY"), path("JPEG_INCLUDE_DIR")), suggestions(output, Map.of()));
    }

    @Test
    public void testNothingToSuggest() {
        assertEquals(List.of(), suggestions("CMake Error: The source directory does not exist.\n", Map.of()));
    }

    private List<CMakeConfigureOutput.Suggestion> suggestions(String output, Map<String, String> cacheVariables) {
        return CMakeConfigureOutput.read(output, myTempDir.toFile(), cacheVariables).suggestions();
    }

    private void write(String text) throws Exception {
        Files.writeString(myTempDir.resolve("CMakeLists.txt"), text);
    }

    private static CMakeConfigureOutput.Suggestion on(String name) {
        return new CMakeConfigureOutput.Suggestion(name, "ON");
    }

    private static CMakeConfigureOutput.Suggestion path(String name) {
        return new CMakeConfigureOutput.Suggestion(name, "");
    }
}
