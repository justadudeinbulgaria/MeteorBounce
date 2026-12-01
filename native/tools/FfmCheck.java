import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

/**
 * Loads a native library build exactly like NativeLibraryLoader (FFM SymbolLookup), checks every symbol
 * the client binds and makes a real call. Used to verify cross-compiled builds on their target OS:
 *   javac --release 25 FfmCheck.java && java --enable-native-access=ALL-UNNAMED FfmCheck path/to/library
 */
public class FfmCheck {
    public static void main(String[] args) throws Throwable {
        String[] symbols = "batch_cull_entities_native batch_frustum_cull_native batch_project_entities_simd native_imgui_generate_frametime_primitives native_imgui_generate_memory_primitives native_imgui_get_memory_stats native_imgui_init native_imgui_push_memory_sample native_imgui_resize native_imgui_shutdown native_perf_get_stats native_perf_push_frame native_perf_push_network native_solve_human_rotation solve_hotpoint_native ".trim().split(" ");
        try (Arena arena = Arena.ofConfined()) {
            SymbolLookup lookup = SymbolLookup.libraryLookup(Path.of(args[0]), arena);
            int missing = 0;
            for (String s : symbols) if (lookup.find(s).isEmpty()) { System.out.println("MISSING " + s); missing++; }
            MethodHandle init = Linker.nativeLinker().downcallHandle(lookup.find("native_imgui_init").orElseThrow(),
                FunctionDescriptor.ofVoid(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
            init.invokeExact(1920, 1080);
            System.out.println("loaded " + args[0] + ": " + (symbols.length - missing) + "/" + symbols.length + " symbols, native call ok");
        }
    }
}
