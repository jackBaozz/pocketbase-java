package io.github.jackbaozz.pocketbase.server.internal;

/** Standalone callback pages which do not depend on an authenticated Admin UI session. */
record OAuth2RedirectPage(int status, String body, String warning) {
  static OAuth2RedirectPage result(boolean success, String warning) {
    String title = success ? "Authentication completed" : "Authentication failed";
    String detail = success ? "You can close this window and go back to the app."
        : "You can close this window and go back to the app to try again.";
    return page(success ? 200 : 400, title, "<p>" + detail + "</p><script>window.close()</script>", warning);
  }

  static OAuth2RedirectPage confirm(
      String state, String key, String connectionIp, String redirectIp, String warning, String path) {
    String reason = connectionIp.isEmpty() || connectionIp.equals(redirectIp) ? """
        <p>The host that initiated the authentication differs from the redirect.</p>
        <p><strong>If you don't trust the origin of the request, please cancel the authentication.</strong></p>
        """ : """
        <p>We need an extra confirmation to ensure that it was you who initiated the request.</p>
        <p>The client IP (<strong>%s</strong>) that started the authentication is different from the one
           that was just authorized (<strong>%s</strong>).</p>
        <p><strong>If you don't recognize the above IP addresses, please cancel the authentication.</strong></p>
        """.formatted(escape(connectionIp), escape(redirectIp));
    return page(200, "Confirm authentication", reason + """
        <form action="%s" method="POST">
          <input type="hidden" name="state" value="%s">
          <button type="submit">Cancel authentication</button>
          <button type="submit" name="key" value="%s">Confirm authentication</button>
        </form>
        """.formatted(escape(path), escape(state), escape(key)), warning);
  }

  private static OAuth2RedirectPage page(int status, String title, String content, String warning) {
    return new OAuth2RedirectPage(status, """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width, initial-scale=1">
          <title>%s</title>
          <style>
            :root { color-scheme: light dark; font: 16px/1.5 system-ui, sans-serif; }
            main { max-width: 36rem; margin: 12vh auto 0; padding: 1.25rem; text-align: center; }
            form { display: grid; gap: .75rem; max-width: 22rem; margin: 1.5rem auto; }
            @media (min-width: 32rem) { form { grid-template-columns: 1fr 1fr; } }
            button { padding: .65rem 1rem; font: inherit; line-height: 1.2; cursor: pointer; }
          </style>
        </head>
        <body><main><h1>%s</h1>%s</main></body>
        </html>
        """.formatted(title, title, content), warning);
  }

  private static String escape(String value) {
    return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;");
  }
}
