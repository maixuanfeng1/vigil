package com.vigil.app;

/** Shared RFC 8259 lexical primitives for dependency-free JSON readers. */
class JsonScanner {
    final String input;
    final int length;
    int pos;

    JsonScanner(String input) {
        this.input = input;
        this.length = input.length();
    }

    boolean atEnd() {
        return pos == length;
    }

    void skipWhitespace() {
        while (pos < length) {
            char c = input.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
            else break;
        }
    }

    boolean consume(char expected) {
        if (pos < length && input.charAt(pos) == expected) {
            pos++;
            return true;
        }
        return false;
    }

    String readString() {
        if (!consume('"')) return null;
        StringBuilder sb = new StringBuilder();
        while (pos < length) {
            char c = input.charAt(pos++);
            if (c == '"') return sb.toString();
            if (c < 0x20) return null;
            if (c == '\\') {
                if (pos >= length) return null;
                char esc = input.charAt(pos++);
                switch (esc) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (pos + 4 > length) return null;
                        int codePoint = 0;
                        for (int i = 0; i < 4; i++) {
                            int digit = hexDigit(input.charAt(pos++));
                            if (digit < 0) return null;
                            codePoint = (codePoint << 4) | digit;
                        }
                        sb.append((char) codePoint);
                        break;
                    default:
                        return null;
                }
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    static int hexDigit(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return 10 + (c - 'a');
        if (c >= 'A' && c <= 'F') return 10 + (c - 'A');
        return -1;
    }
}
