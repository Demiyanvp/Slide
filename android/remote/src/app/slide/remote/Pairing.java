package app.slide.remote;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Данные для подключения, которые доска кодирует в QR-коде.
 * Формат: "slide:КОД" или "slide:КОД;lan=IP:порт" (адрес только если у доски есть сеть).
 */
final class Pairing {
    private static final Pattern FORMAT = Pattern.compile(
            "^slide:([A-Za-z0-9-]{8,9})(?:;lan=([A-Za-z0-9.\\-]+:[0-9]{2,5}))?$",
            Pattern.CASE_INSENSITIVE);

    final String code;
    /** Адрес доски в локальной сети или null. */
    final String lan;

    private Pairing(String code, String lan) {
        this.code = code;
        this.lan = lan;
    }

    /** Разбирает текст QR-кода. Возвращает null, если это не QR-код Слайда. */
    static Pairing parse(String raw) {
        if (raw == null) return null;
        Matcher m = FORMAT.matcher(raw.trim());
        if (!m.matches()) return null;
        String code = Relay.normalize(m.group(1));
        if (!Relay.isValid(code)) return null;
        return new Pairing(code, m.group(2));
    }
}
