package com.repoimpact.security;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * Prints a BCrypt hash for the password given as the only argument, to put in
 * {@code REPOIMPACT_ADMIN_PASSWORD_HASH}. Passing a password on the command line leaves it in the shell history:
 * prefer {@code docs/phase-6-security.md}, which also shows a way that prompts for it.
 */
public final class HashPassword {

    private HashPassword() {
    }

    public static void main(String[] args) {
        char[] password;
        if (args.length == 1) {
            password = args[0].toCharArray();
        } else if (System.console() != null) {
            password = System.console().readPassword("Password: ");
        } else {
            System.err.println("usage: HashPassword <password>   (or run from a terminal to be prompted)");
            System.exit(2);
            return;
        }
        System.out.println(new BCryptPasswordEncoder().encode(new String(password)));
    }
}
