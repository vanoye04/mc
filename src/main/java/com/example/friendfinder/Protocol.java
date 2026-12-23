package com.example.friendfinder;

import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * Wire format for Friend Finder. All traffic is private messages (/msg), and every
 * message is only accepted when the server says who really sent it (see FriendFinder.onChat).
 */
final class Protocol {
    private Protocol() {}

    static final String NAME = "[A-Za-z0-9_]{3,16}";
    static final String NONCE = "[a-z0-9]{6}";

    /** Private message as shown to the receiver: "Name whispers to you: body". Anchored, so public chat can't match. */
    static final Pattern WHISPER = Pattern.compile("(" + NAME + ") whispers to you: (.*)", Pattern.DOTALL);

    /** Request: "FF-REQ <requester> <nonce>". Human text such as "Where are you?" may come before it. */
    static final Pattern REQUEST = Pattern.compile("(?:.*\\s)?FF-REQ (" + NAME + ") (" + NONCE + ")", Pattern.DOTALL);

    /** Reply: the whole body must be "FF-POS <name> <nonce> <x> <y> <z> <dimension>". */
    static final Pattern REPLY = Pattern.compile(
            "FF-POS (" + NAME + ") (" + NONCE + ") (-?\\d{1,9}) (-?\\d{1,9}) (-?\\d{1,9}) ([a-z0-9_.:/-]{1,80})");

    static final Pattern VALID_NAME = Pattern.compile(NAME);

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";

    static String nonce() {
        StringBuilder sb = new StringBuilder(6);
        for (int i = 0; i < 6; i++) sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return sb.toString();
    }
}
