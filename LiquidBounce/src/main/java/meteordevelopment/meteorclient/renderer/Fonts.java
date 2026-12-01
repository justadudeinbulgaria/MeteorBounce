/*
 * Headless Meteor sandbox patch.
 *
 * The original Fonts class instantiates CustomTextRenderer, which pulls in
 * MeteorRenderPipelines and crashes because Meteor's renderer mixins are not
 * loaded in this Frankenstein setup. This stub keeps the public API intact
 * while disabling all font loading/rendering logic so the sandbox can init.
 */
package meteordevelopment.meteorclient.renderer;

import java.util.ArrayList;
import java.util.List;
import meteordevelopment.meteorclient.renderer.text.CustomTextRenderer;
import meteordevelopment.meteorclient.renderer.text.FontFace;
import meteordevelopment.meteorclient.renderer.text.FontFamily;
import meteordevelopment.meteorclient.utils.PreInit;

public class Fonts {
    public static final String[] BUILTIN_FONTS = new String[0];

    public static String DEFAULT_FONT_FAMILY = null;
    public static FontFace DEFAULT_FONT = null;
    public static final List<FontFamily> FONT_FAMILIES = new ArrayList<>();
    public static CustomTextRenderer RENDERER = null;

    private Fonts() {
    }

    /**
     * The upstream jar version of this method carries @PreInit; keeping a
     * no-op annotated version here lets ReflectInit resolve and "run" it
     * without pulling in Meteor's font loading.
     */
    @PreInit
    public static void init() {
        // No-op: we do not use Meteor's font rendering.
    }

    public static void refresh() {
        // No-op: we do not use Meteor's font rendering.
    }

    public static void load(FontFace face) {
        // No-op: we do not use Meteor's font rendering.
    }
}
