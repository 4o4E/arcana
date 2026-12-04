package dev.mcharry.arcana.client;

/** A short result may interrupt an ongoing focus hint, without replacing it. */
final class HudHints {
    private static final int NOTICE_TICKS = 50;
    private String focus = "";
    private String notice = "";
    private int noticeUntil;

    void update(String text, boolean persistent, int tick) {
        if (persistent) {
            focus = text;
        } else if (tick >= noticeUntil || !text.equals(notice)) {
            notice = text;
            noticeUntil = tick + NOTICE_TICKS;
        }
    }

    String visible(float now) { return now < noticeUntil ? notice : focus; }

    void clear() {
        focus = notice = "";
        noticeUntil = 0;
    }
}
