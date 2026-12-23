package io.personal.gallery.core.selection;

/** Decision for the original pointer in a held preview. Never commits until release. */
public final class HoldReview {
    public enum Choice { NEUTRAL, TRASH, KEEP, SELECT_TEN, SHARE }
    private HoldReview() {}

    // Horizontal overlap and first-edge contact are inclusive: the card does not
    // have to travel to the middle of a target. All coordinates are in root px.
    public static Choice drop(float dx, float dy, float slop, float centerX, float centerY,
            float halfWidth, float halfHeight, float topLeft, float topRight, float topBottom,
            float bottomLeft, float bottomRight, float bottomTop) {
        Choice intent = choice(dx, dy, slop);
        if (intent == Choice.NEUTRAL || !Float.isFinite(centerX) || !Float.isFinite(centerY)
                || !Float.isFinite(halfWidth) || !Float.isFinite(halfHeight)
                || !Float.isFinite(topLeft) || !Float.isFinite(topRight) || !Float.isFinite(topBottom)
                || !Float.isFinite(bottomLeft) || !Float.isFinite(bottomRight) || !Float.isFinite(bottomTop)
                || halfWidth <= 0f || halfHeight <= 0f || topLeft >= topRight
                || bottomLeft >= bottomRight || topBottom >= bottomTop) return Choice.NEUTRAL;
        if (intent == Choice.TRASH && centerX + halfWidth >= topLeft && centerX - halfWidth <= topRight
                && centerY - halfHeight <= topBottom) return intent;
        if (intent == Choice.KEEP && centerX + halfWidth >= bottomLeft && centerX - halfWidth <= bottomRight
                && centerY + halfHeight >= bottomTop) return intent;
        return Choice.NEUTRAL;
    }

    public static boolean inPreviewHalf(float y, float height) {
        return Float.isFinite(y) && Float.isFinite(height) && height > 0f
                && y >= height * .5f && y <= height;
    }
    public static Choice choice(float dx, float dy, float threshold) {
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || !Float.isFinite(threshold)
                || threshold <= 0f || Math.abs(dy) < threshold || Math.abs(dy) < 1.5f * Math.abs(dx)) {
            return Choice.NEUTRAL;
        }
        return dy < 0f ? Choice.TRASH : Choice.KEEP;
    }
}
