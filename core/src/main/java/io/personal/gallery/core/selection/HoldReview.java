package io.personal.gallery.core.selection;

/** Decision for the original pointer in a held preview. Never commits until release. */
public final class HoldReview {
    public enum Choice { NEUTRAL, TRASH, KEEP }
    private HoldReview() {}
    public static Choice choice(float dx, float dy, float threshold) {
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || !Float.isFinite(threshold)
                || threshold <= 0f || Math.abs(dy) < threshold || Math.abs(dy) < 1.5f * Math.abs(dx)) {
            return Choice.NEUTRAL;
        }
        return dy < 0f ? Choice.TRASH : Choice.KEEP;
    }
}
