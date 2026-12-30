package app.phoneagent;

import android.graphics.Color;

/**
 * Pilot's light look (the redesign, matched to Linear's light app): grays carry everything, one indigo accent.
 * The same values as Brand in Theme.kt, for the overlays drawn without Compose (dot, bubble, island, guide ring).
 */
final class Tokens {
    private Tokens() {}
    static final int GROUND = Color.rgb(0xfd, 0xfd, 0xfd);   // app background
    static final int RAISED = Color.WHITE;                     // dot, bubble, island
    static final int SHEET = Color.rgb(0xfb, 0xf9, 0xfb);
    static final int FILL = Color.rgb(0xf1, 0xef, 0xf2);       // buttons
    static final int CHIP = Color.rgb(0xf4, 0xf2, 0xf5);
    static final int LINE = Color.rgb(0xea, 0xe9, 0xeb);       // hairlines
    static final int TEXT = Color.rgb(0x1b, 0x1a, 0x1d);
    static final int TEXT2 = Color.rgb(0x3d, 0x3c, 0x3f);
    static final int TEXT3 = Color.rgb(0x8f, 0x8d, 0x92);
    static final int TEXT4 = Color.rgb(0xbc, 0xbb, 0xbf);
    static final int ACCENT = Color.rgb(0x5e, 0x6a, 0xd2);
    static final int GREEN = Color.rgb(0x4c, 0xb7, 0x82);
    static final int RED = Color.rgb(0xeb, 0x57, 0x57);
    static final int OFF = Color.rgb(0xe4, 0xe3, 0xe7);
    /** The one soft shadow under raised parts (with a 1 dp LINE outline). */
    static final int SHADOW = Color.argb(36, 20, 19, 24);
    /** Inter with Linear's character variants (single-storey a is off; open digits). */
    static final String FEATURES = "'cv01', 'ss03'";
}
