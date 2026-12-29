package io.devflow.auth.internal.support;

/** Language of an account email, as named by the page that asked for it. */
public enum EmailLanguage {
    VI, EN;

    /** Never rejects a request: anything other than {@code en} means Vietnamese, the default of the web app. */
    public static EmailLanguage of(String requested) {
        return "en".equalsIgnoreCase(requested) ? EN : VI;
    }

    /** Picks the template file: the English one has no language in its name. */
    public String template(String name, String extension) {
        return "templates/email/" + name + (this == EN ? "" : ".vi") + "." + extension;
    }
}
