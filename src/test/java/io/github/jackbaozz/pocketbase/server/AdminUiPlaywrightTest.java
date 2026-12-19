package io.github.jackbaozz.pocketbase.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.LoadState;
import com.microsoft.playwright.options.WaitForSelectorState;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.TestAbortedException;

/**
 * Playwright-based smoke tests for Admin UI rendering and navigation. Full CRUD workflows are
 * covered by JsSdkSmokeTest and BehaviorFixturesTest.
 */
public class AdminUiPlaywrightTest {

  private static Playwright playwright;
  private static Browser browser;

  private LocalPocketBase server;
  private String baseUrl;
  private BrowserContext context;
  private Page page;

  @TempDir
  Path dataDir;

  @BeforeAll
  static void initAll() {
    TestDatabaseFactory.init();
    playwright =
        Playwright.create(
            new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
    browser = launchBrowser();
  }

  @AfterAll
  static void tearDownAll() {
    if (browser != null) {
      browser.close();
    }
    if (playwright != null) {
      playwright.close();
    }
  }

  @BeforeEach
  void setUp() throws Exception {
    ServerConfig config = new ServerConfig("127.0.0.1", 0, dataDir, null, null, null);
    server = TestDatabaseFactory.start(config);
    baseUrl = "http://localhost:" + server.port();

    context = browser.newContext(new Browser.NewContextOptions().setLocale("en-US"));
    context.addInitScript(
        "if (window.location.origin !== 'null') { window.localStorage.setItem('i18nextLng', 'en'); }");
    page = context.newPage();
  }

  private static Browser launchBrowser() {
    RuntimeException lastFailure = null;
    for (int attempt = 0; attempt < 3; attempt++) {
      try {
        return playwright
            .chromium()
            .launch(new BrowserType.LaunchOptions().setHeadless(true).setChannel("chrome"));
      } catch (RuntimeException e) {
        lastFailure = e;
        try {
          Thread.sleep(500L);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new TestAbortedException(
              "Interrupted while launching Chrome for Admin UI Playwright tests.", interrupted);
        }
      }
    }
    try {
      return playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
    } catch (RuntimeException e) {
      if (lastFailure != null) {
        e.addSuppressed(lastFailure);
      }
      throw new TestAbortedException(
          "Chrome/Chromium is unavailable for Admin UI Playwright tests.", e);
    }
  }

  @AfterEach
  void tearDown() {
    if (context != null) {
      context.close();
    }
    if (server != null) {
      server.close();
    }
  }

  /** Helper: bootstrap superuser and navigate to the main dashboard. */
  private void bootstrapAndLogin(String email) {
    page.navigate(baseUrl + "/_/");
    page.waitForSelector("input[type='email']");
    page.fill("input[type='email']", email);
    for (var input : page.querySelectorAll("input[type='password']")) {
      input.fill("Password_123456");
    }
    page.click("button[type='submit']");
    page.waitForSelector(".page-header", new Page.WaitForSelectorOptions().setTimeout(10000));
    // The dashboard starts several collection/settings requests after authentication. Wait until
    // those reads settle before the test sends DDL through the browser, otherwise SQLite schema
    // writes can race the initial Admin UI requests on a loaded CI runner.
    page.waitForLoadState(
        LoadState.NETWORKIDLE, new Page.WaitForLoadStateOptions().setTimeout(10000));
  }

  private void createCollectionFromBrowser(String name) {
    page.evaluate(
        """
            async (name) => {
              const token = window.localStorage.getItem('pbj_token');
              const response = await fetch('/api/collections', {
                method: 'POST',
                headers: {
                  'Accept': 'application/json',
                  'Authorization': 'Bearer ' + token,
                  'Content-Type': 'application/json'
                },
                body: JSON.stringify({
                  name,
                  fields: [{ name: 'title', type: 'text', required: true }]
                })
              });
              if (!response.ok) {
                throw new Error(await response.text());
              }
            }
            """,
        name);
  }

  private void createRecordCollectionFromBrowser(String name) {
    page.evaluate(
        """
            async (name) => {
              const token = window.localStorage.getItem('pbj_token');
              const headers = {
                'Accept': 'application/json',
                'Authorization': 'Bearer ' + token,
                'Content-Type': 'application/json'
              };
              const collection = await fetch('/api/collections', {
                method: 'POST',
                headers,
                body: JSON.stringify({
                  name,
                  fields: [{ name: 'title', type: 'text', required: true }]
                })
              });
              if (!collection.ok) {
                throw new Error(await collection.text());
              }
            }
            """,
        name);
  }

  private void createSelfReferentialCascadeCollectionFromBrowser(String name) {
    page.evaluate(
        """
            async (name) => {
              const token = window.localStorage.getItem('pbj_token');
              const headers = {
                'Accept': 'application/json',
                'Authorization': 'Bearer ' + token,
                'Content-Type': 'application/json'
              };
              const collectionId = `${name}_id`;
              const collection = await fetch('/api/collections', {
                method: 'POST',
                headers,
                body: JSON.stringify({
                  id: collectionId,
                  name,
                  fields: [
                    { name: 'title', type: 'text', required: true },
                    {
                      name: 'parent',
                      type: 'relation',
                      collectionId,
                      cascadeDelete: true,
                      maxSelect: 1
                    }
                  ]
                })
              });
              if (!collection.ok) {
                throw new Error(await collection.text());
              }
              const record = await fetch(`/api/collections/${encodeURIComponent(name)}/records`, {
                method: 'POST',
                headers,
                body: JSON.stringify({ title: 'Cascade parent' })
              });
              if (!record.ok) {
                throw new Error(await record.text());
              }
            }
            """,
        name);
  }

  private String createOAuthAuthCollectionFromBrowser(String name) {
    return String.valueOf(
        page.evaluate(
            """
                async (name) => {
                  const token = window.localStorage.getItem('pbj_token');
                  const headers = {
                    'Accept': 'application/json',
                    'Authorization': 'Bearer ' + token,
                    'Content-Type': 'application/json'
                  };
                  const collection = await fetch('/api/collections', {
                    method: 'POST',
                    headers,
                    body: JSON.stringify({
                      name,
                      type: 'auth',
                      fields: [],
                      oauth2: {
                        enabled: true,
                        providers: [{
                          name: 'oidc',
                          clientId: 'client-123',
                          clientSecret: 'secret-456',
                          authURL: 'http://127.0.0.1/authorize',
                          tokenURL: 'http://127.0.0.1/token',
                          userInfoURL: 'http://127.0.0.1/userinfo',
                          scopes: ['openid', 'email'],
                          pkce: true
                        }]
                      }
                    })
                  });
                  if (!collection.ok) {
                    throw new Error(await collection.text());
                  }
                  const record = await fetch(`/api/collections/${encodeURIComponent(name)}/records`, {
                    method: 'POST',
                    headers,
                    body: JSON.stringify({
                      email: 'oauth-ui@example.com',
                      password: 'Password_123456',
                      passwordConfirm: 'Password_123456'
                    })
                  });
                  if (!record.ok) {
                    throw new Error(await record.text());
                  }
                  return (await record.json()).id;
                }
                """,
            name));
  }

  private void assertHashRoute(String hash, String selector) {
    page.navigate("about:blank");
    page.navigate(baseUrl + "/_/" + hash);
    page.waitForSelector(selector, new Page.WaitForSelectorOptions().setTimeout(10000));
    assertEquals(hash, page.evaluate("window.location.hash"));
  }

  private void waitForCollectionRoute(String name) {
    page.waitForSelector(
        ".breadcrumbs span[title='" + name + "']",
        new Page.WaitForSelectorOptions().setTimeout(10000));
  }

  @Test
  void testInitialAdminSetupAndLogin() {
    page.navigate(baseUrl + "/_/");
    page.waitForSelector("input[type='email']");
    page.fill("input[type='email']", "admin@example.com");
    page.fill("input[type='password']", "Password_123456");
    page.click("button[type='submit']");

    // After bootstrap, the dashboard should load
    page.waitForSelector(".page-header", new Page.WaitForSelectorOptions().setTimeout(10000));
    assertTrue(page.content().contains("Collections") || page.content().contains("New collection"));
  }

  @Test
  void testCollectionEditorDrawerRenders() {
    bootstrapAndLogin("admin2@example.com");

    // The collection editor is a right-side drawer in the current Admin UI.
    page.click("button:has-text('New collection')");
    page.waitForSelector(".drawer-backdrop", new Page.WaitForSelectorOptions().setTimeout(5000));

    page.waitForSelector(
        ".drawer-panel[aria-label='New Collection']",
        new Page.WaitForSelectorOptions().setTimeout(5000));

    // Verify the Name input exists
    page.waitForSelector(
        "input[placeholder='posts']", new Page.WaitForSelectorOptions().setTimeout(5000));

    // Verify field type buttons exist (text, number, bool, etc.)
    assertTrue(
        page.locator("button:has-text('text')").count() > 0,
        "Should have 'text' field type button");
    assertTrue(
        page.locator("button:has-text('number')").count() > 0,
        "Should have 'number' field type button");
    assertTrue(
        page.locator("button:has-text('bool')").count() > 0,
        "Should have 'bool' field type button");

    // Close the modal
    page.click(".drawer-backdrop button[title='Close']");
    page.waitForSelector(
        ".drawer-backdrop",
        new Page.WaitForSelectorOptions().setState(WaitForSelectorState.HIDDEN).setTimeout(5000));
  }

  @Test
  void testNavigateToSettings() {
    bootstrapAndLogin("admin3@example.com");

    // Click the Settings header link
    page.click("button.header-link:has-text('Settings')");

    // Settings view shows a settings sidebar and the General settings page
    page.waitForSelector(".settings-sidebar", new Page.WaitForSelectorOptions().setTimeout(5000));
    assertTrue(page.content().contains("General") || page.content().contains("Settings"));
  }

  private void assertFooterLinksAndVersion() {
    page.waitForSelector(".page-footer", new Page.WaitForSelectorOptions().setTimeout(5000));
    var docsLink = page.locator(".page-footer a.footer-link[title='Docs']");
    assertEquals("https://pocketbase.io/docs", docsLink.getAttribute("href"));
    assertEquals("_blank", docsLink.getAttribute("target"));
    assertEquals("noopener noreferrer", docsLink.getAttribute("rel"));
    var versionLink = page.locator(".page-footer a.footer-link[title='PocketBase Java GitHub']");
    assertEquals("https://github.com/jackBaozz/pocketbase-java", versionLink.getAttribute("href"));
    assertEquals("PocketBase v0.7.2", versionLink.textContent().trim());
    assertEquals(0, page.locator("a[href^='javascript:']").count());
  }

  @Test
  void testCoreHashRoutesRenderAdminWorkflows() {
    List<String> unexpectedErrors = new ArrayList<>();
    page.onPageError(unexpectedErrors::add);
    page.onConsoleMessage(
        msg -> {
          if ("error".equals(msg.type()) && msg.text().contains("javascript:")) {
            unexpectedErrors.add(msg.text());
          }
        });

    bootstrapAndLogin("admin4@example.com");
    createCollectionFromBrowser("ui_hash_posts");

    // Legacy schema links intentionally fall back to the records view; schema editing now lives
    // in the collection settings drawer opened from the records toolbar.
    assertHashRoute("#/collections/ui_hash_posts/schema", ".records-page");
    assertHashRoute("#/collections/ui_hash_posts/records", ".records-page");
    assertFooterLinksAndVersion();
    assertHashRoute("#/settings", ".application-settings-footer");
    assertHashRoute("#/settings/mail", "#test-email-recipient");
    assertHashRoute("#/settings/storage", "#s3-enabled");
    assertHashRoute("#/settings/backups", ".backups-surface");
    assertHashRoute("#/settings/crons", ".crons-surface");
    assertHashRoute("#/settings/export-collections", ".export-transfer-surface");
    assertHashRoute("#/settings/import-collections", "#import-collections-json");
    assertHashRoute("#/settings/sql", "#sql-query");
    assertHashRoute("#/logs", ".logs-page");
    assertFooterLinksAndVersion();
    assertTrue(unexpectedErrors.isEmpty(), "Unexpected browser errors: " + unexpectedErrors);
  }

  @Test
  void testAdminShowsAnExplanationWhenJavaScriptIsDisabled() {
    try (BrowserContext noJs = browser.newContext(new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
      Page fallback = noJs.newPage();
      fallback.navigate(baseUrl + "/_/");
      var notice = fallback.locator("noscript");
      assertTrue(notice.isVisible());
      assertEquals("PocketBase UI requires JavaScript to work.", notice.textContent());
    }
  }

  @Test
  void testSearchHistoryWidthStaysFixedAsQueriesChange() {
    bootstrapAndLogin("search-history@example.com");
    createCollectionFromBrowser("ui_search_history");
    assertHashRoute("#/collections/ui_search_history/records", ".records-page");

    String query = "title ~ '" + "long filter text ".repeat(20).trim() + "'";
    var recordsHistory = page.locator(".records-searchbar .search-history-trigger");
    var openHistory = page.locator(".search-history-popup:popover-open");
    recordsHistory.click();
    openHistory.waitFor();
    assertEquals(400.0, openHistory.boundingBox().width, 1.0);
    assertTrue(openHistory.textContent().contains("Your recent searches will show up here."));
    page.keyboard().press("Escape");
    openHistory.waitFor(new com.microsoft.playwright.Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN));

    page.fill("#records-filter", query);
    page.locator("#records-filter").press("Enter");
    recordsHistory.click();
    assertEquals(400.0, openHistory.boundingBox().width, 1.0);
    assertEquals(query, openHistory.locator(".search-history-value").getAttribute("title"));
    openHistory.locator(".search-history-remove").click();
    assertTrue(openHistory.textContent().contains("Your recent searches will show up here."));

    assertHashRoute("#/logs", ".logs-page");
    page.setViewportSize(360, 740);
    page.fill("#logs-filter", "level >= 0");
    page.locator("#logs-filter").press("Enter");
    page.fill("#logs-filter", "level = 8");
    page.locator(".logs-searchbar .search-history-trigger").click();
    var bounds = openHistory.boundingBox();
    assertEquals(324.0, bounds.width, 1.0);
    assertTrue(bounds.x >= 0 && bounds.x + bounds.width <= 360);
    openHistory.locator(".search-history-value").click();
    assertEquals("level >= 0", page.locator("#logs-filter").inputValue());
    assertTrue(page.url().contains("filter=level"));
  }

  @Test
  void testSelfReferentialCascadeDeleteReloadsRecordsFromServer() {
    bootstrapAndLogin("admin-cascade@example.com");
    createSelfReferentialCascadeCollectionFromBrowser("ui_cascade_posts");

    // Creating a collection through fetch does not update the already-mounted collection list.
    // Reload from a blank document so the route bootstraps against the newly persisted schema.
    page.navigate("about:blank");
    page.navigate(baseUrl + "/_/#/collections/ui_cascade_posts/records");
    page.waitForSelector(".records-page", new Page.WaitForSelectorOptions().setTimeout(10000));
    waitForCollectionRoute("ui_cascade_posts");
    page.waitForSelector(
        "tr:has-text('Cascade parent')", new Page.WaitForSelectorOptions().setTimeout(10000));

    AtomicInteger listReloads = new AtomicInteger();
    page.onRequest(
        request -> {
          if ("GET".equals(request.method())
              && request.url().contains("/api/collections/ui_cascade_posts/records?")) {
            listReloads.incrementAndGet();
          }
        });
    listReloads.set(0);

    page.click("tr:has-text('Cascade parent') .checkbox-button");
    page.waitForSelector(".selection-tray-delete", new Page.WaitForSelectorOptions().setTimeout(5000));
    page.click(".selection-tray-delete");
    page.waitForSelector(".confirm-dialog", new Page.WaitForSelectorOptions().setTimeout(5000));
    page.click(".confirm-actions button.danger");
    page.waitForSelector(
        "tr:has-text('Cascade parent')",
        new Page.WaitForSelectorOptions()
            .setState(WaitForSelectorState.HIDDEN)
            .setTimeout(10000));

    assertTrue(listReloads.get() > 0, "Cascade-aware deletion must reload the record list.");
  }

  @Test
  void testCollectionRecordAndOAuthEditorWorkflows() {
    bootstrapAndLogin("admin5@example.com");
    createRecordCollectionFromBrowser("ui_workflow_posts");

    page.navigate("about:blank");
    page.navigate(baseUrl + "/_/#/collections/ui_workflow_posts/schema");
    page.waitForSelector(".records-page", new Page.WaitForSelectorOptions().setTimeout(10000));

    page.click("button[aria-label='Collection settings']");
    page.waitForSelector(
        ".drawer-backdrop:has-text('Edit ui_workflow_posts')",
        new Page.WaitForSelectorOptions().setTimeout(5000));
    page.waitForSelector(
        ".field-builder-panel", new Page.WaitForSelectorOptions().setTimeout(5000));
    page.click(".collection-modal-tabs button:has-text('API rules')");
    // Rules start locked (superusers only, i.e. null) and only expose an editor once unlocked,
    // which is what keeps a null rule from being saved back as an empty "public" rule.
    page.waitForSelector(
        ".collection-rules-panel .rule-field.locked",
        new Page.WaitForSelectorOptions().setTimeout(5000));
    page.click(
        ".collection-rules-panel .rule-field.locked button:has-text('Unlock and set custom rule')");
    page.waitForSelector(
        ".collection-rules-panel textarea", new Page.WaitForSelectorOptions().setTimeout(5000));
    page.click(".drawer-backdrop button[title='Close']");
    // Unlocking is an unsaved change, so closing asks for confirmation first.
    page.waitForSelector(".confirm-dialog", new Page.WaitForSelectorOptions().setTimeout(5000));
    page.click(".confirm-actions button.danger");
    page.waitForSelector(
        ".drawer-backdrop",
        new Page.WaitForSelectorOptions().setState(WaitForSelectorState.HIDDEN).setTimeout(5000));

    page.navigate("about:blank");
    page.navigate(baseUrl + "/_/#/collections/ui_workflow_posts/records");
    page.waitForSelector(".records-page", new Page.WaitForSelectorOptions().setTimeout(10000));
    waitForCollectionRoute("ui_workflow_posts");
    page.click("button.new-record-btn");
    page.waitForSelector(".record-upsert-form", new Page.WaitForSelectorOptions().setTimeout(5000));
    page.fill(
        "textarea[name='ui_workflow_postsRecordJson']",
        """
            {
              "title": "Created from Admin UI"
            }
            """);
    page.click(".record-footer-actions button:has-text('Create')");
    page.waitForSelector(
        ".drawer-backdrop",
        new Page.WaitForSelectorOptions().setState(WaitForSelectorState.HIDDEN).setTimeout(10000));
    page.navigate("about:blank");
    page.navigate(baseUrl + "/_/#/collections/ui_workflow_posts/records");
    page.waitForSelector(".records-page", new Page.WaitForSelectorOptions().setTimeout(10000));
    waitForCollectionRoute("ui_workflow_posts");
    page.waitForSelector(
        "tr:has-text('Created from Admin UI')",
        new Page.WaitForSelectorOptions().setTimeout(10000));

    // Rows are the edit affordance in the current records table; the former per-row Edit button
    // was removed when the table adopted keyboard/row navigation.
    page.click("tr:has-text('Created from Admin UI')");
    page.waitForSelector(".record-upsert-form", new Page.WaitForSelectorOptions().setTimeout(5000));
    page.fill(
        "textarea[name='ui_workflow_postsRecordJson']",
        """
            {
              "title": "Updated from Admin UI"
            }
            """);
    page.click(".record-footer-actions button:has-text('Save changes')");
    page.waitForSelector(
        ".drawer-backdrop",
        new Page.WaitForSelectorOptions().setState(WaitForSelectorState.HIDDEN).setTimeout(10000));
    page.waitForSelector(
        "tr:has-text('Updated from Admin UI')",
        new Page.WaitForSelectorOptions().setTimeout(10000));

    createOAuthAuthCollectionFromBrowser("ui_oauth_users");
    page.navigate("about:blank");
    page.navigate(baseUrl + "/_/#/collections/ui_oauth_users/schema");
    page.waitForSelector(
        ".records-page",
        new Page.WaitForSelectorOptions().setTimeout(10000));
    page.click("button[aria-label='Collection settings']");
    page.waitForSelector(
        ".drawer-panel[aria-label='Edit ui_oauth_users']",
        new Page.WaitForSelectorOptions().setTimeout(5000));
    page.click(".collection-modal-tabs button:has-text('Options')");
    page.waitForSelector(
        ".auth-config-card-wide",
        new Page.WaitForSelectorOptions().setTimeout(5000));
    page.waitForSelector(
        ".oauth-provider-config-card:has-text('OIDC')",
        new Page.WaitForSelectorOptions().setTimeout(5000));

    page.navigate("about:blank");
    page.navigate(baseUrl + "/_/#/collections/ui_oauth_users/records");
    page.waitForSelector(".records-page", new Page.WaitForSelectorOptions().setTimeout(10000));
    waitForCollectionRoute("ui_oauth_users");
    page.waitForSelector(
        "tr:has-text('oauth-ui@example.com')", new Page.WaitForSelectorOptions().setTimeout(10000));
    page.click("tr:has-text('oauth-ui@example.com')");
    page.waitForSelector(".record-upsert-form", new Page.WaitForSelectorOptions().setTimeout(5000));
    page.click(".record-modal-tabs button:has-text('Auth providers')");
    page.waitForSelector(
        ".auth-provider-row:has-text('oidc')", new Page.WaitForSelectorOptions().setTimeout(5000));
  }

  @Test
  void testOAuth2CollectionEditorShowsProviderConfiguration() {
    bootstrapAndLogin("admin6@example.com");
    createOAuthAuthCollectionFromBrowser("ui_oauth_popup_users");

    page.navigate("about:blank");
    page.navigate(baseUrl + "/_/#/collections/ui_oauth_popup_users/schema");
    page.waitForSelector(".records-page", new Page.WaitForSelectorOptions().setTimeout(10000));
    page.click("button[aria-label='Collection settings']");
    page.waitForSelector(
        ".drawer-panel[aria-label='Edit ui_oauth_popup_users']",
        new Page.WaitForSelectorOptions().setTimeout(5000));
    page.click(".collection-modal-tabs button:has-text('Options')");
    page.waitForSelector(
        ".oauth-provider-config-card:has-text('OIDC')",
        new Page.WaitForSelectorOptions().setTimeout(5000));
    page.waitForSelector(
        ".oidc-discovery-assistant",
        new Page.WaitForSelectorOptions().setTimeout(5000));
  }

  @Test
  void testInvalidStoredTokenReturnsToLoginAndCanAuthenticateAgain() {
    bootstrapAndLogin("expired-ui@example.com");
    page.evaluate("localStorage.setItem('pbj_token', 'unknown-v042-test-token')");
    page.reload();
    page.waitForSelector("input[type='password']", new Page.WaitForSelectorOptions().setTimeout(10000));
    page.waitForFunction("() => !localStorage.getItem('pbj_token')");
    page.fill("input[type='email']", "expired-ui@example.com");
    page.fill("input[type='password']", "Password_123456");
    page.click("button[type='submit']");
    page.waitForSelector(".page-header", new Page.WaitForSelectorOptions().setTimeout(10000));
    page.waitForFunction(
        "() => localStorage.getItem('pbj_token') && localStorage.getItem('pbj_token') !== 'unknown-v042-test-token'");
  }

  @Test
  void testUnauthorizedTabReturnsToLoginWithoutClearingTheOtherTabsSession() {
    bootstrapAndLogin("tab-session@example.com");
    String originalToken = (String) page.evaluate("localStorage.getItem('pbj_token')");
    try (Page sibling = context.newPage()) {
      sibling.navigate(baseUrl + "/api/health");
      sibling.evaluate("localStorage.setItem('pbj_token', 'other-tab-session')");

      var rejectedCurrentSession = new java.util.concurrent.atomic.AtomicBoolean();
      page.route("**/api/logs**", route -> {
        if (String.valueOf(route.request().headers().get("authorization")).equals("Bearer " + originalToken)) {
          rejectedCurrentSession.set(true);
        }
        route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
            .setStatus(401)
            .setContentType("application/json")
            .setBody("{\"status\":401,\"message\":\"Missing or invalid authentication.\",\"data\":{}}"));
      });
      page.navigate(baseUrl + "/_/#/logs");
      page.waitForSelector(".auth-form input[type='email']", new Page.WaitForSelectorOptions().setTimeout(10000));
      assertTrue(rejectedCurrentSession.get());
      assertEquals("other-tab-session", sibling.evaluate("localStorage.getItem('pbj_token')"));
    }
  }

  @Test
  void testOAuthRedirectPagesStayOnTheirResultWithAnInvalidStoredToken() {
    bootstrapAndLogin("oauth-redirect-ui@example.com");
    page.evaluate("localStorage.setItem('pbj_token', 'stale-oauth-test-token')");
    // Treat the result as a direct navigation and verify its fallback content without closing the test tab.
    context.addInitScript("window.close = () => { window.oauthResultCloseRequested = true; };");
    for (String result : List.of("success", "failure")) {
      String hash = "#/auth/oauth2-redirect-" + result;
      page.navigate("about:blank");
      page.navigate(baseUrl + "/_/" + hash);
      page.waitForLoadState(LoadState.NETWORKIDLE);
      page.waitForFunction("() => window.oauthResultCloseRequested === true");
      assertEquals(hash, page.evaluate("window.location.hash"));
      assertEquals("success".equals(result) ? "OAuth2 sign-in complete" : "OAuth2 sign-in failed",
          page.locator(".oauth-redirect-page h2").textContent().trim());
      assertEquals("stale-oauth-test-token", page.evaluate("localStorage.getItem('pbj_token')"));
    }
  }

  @Test
  void testWebmFilesUseVideoPreviewInRecordEditor() {
    bootstrapAndLogin("webm-ui@example.com");
    String recordId = (String) page.evaluate("""
        async () => {
          const Authorization = localStorage.getItem('pbj_token');
          const collection = await fetch('/api/collections', {
            method: 'POST', headers: { Authorization, 'Content-Type': 'application/json' },
            body: JSON.stringify({ name: 'ui_webm_assets', viewRule: '', fields: [
              {name: 'clip', type: 'file', mimeTypes: ['video/webm']}
            ] })
          });
          if (!collection.ok) throw Error(await collection.text());
          // MIME and preview routing only. No video decoder is required for this fixture.
          const body = new FormData();
          body.append('clip', new File([new Uint8Array([26, 69, 223, 163, 128])], 'preview.webm',
            {type: 'video/webm'}));
          const record = await fetch('/api/collections/ui_webm_assets/records', {
            method: 'POST', headers: { Authorization }, body
          });
          if (!record.ok) throw Error(await record.text());
          return (await record.json()).id;
        }
        """);
    page.navigate("about:blank");
    page.navigate(baseUrl + "/_/#/collections/ui_webm_assets/records?record=" + recordId);
    page.locator(".file-field-item button[aria-label='Preview']").click();
    var preview = page.locator(".file-preview-dialog video");
    preview.waitFor();
    assertEquals("video/webm", page.evaluate("""
        async () => {
          const url = document.querySelector('.file-preview-dialog video').src;
          const response = await fetch(url, { method: 'HEAD' });
          if (!response.ok) throw Error(`WebM preview returned ${response.status}`);
          return response.headers.get('Content-Type');
        }
        """));
  }

  @Test
  void testOAuthProviderOrderingSavesAndReloads() {
    bootstrapAndLogin("provider-order-ui@example.com");
    createOAuthAuthCollectionFromBrowser("ui_ordered_oauth");
    page.evaluate("""
        async () => {
          const response = await fetch('/api/collections/ui_ordered_oauth', {
            method: 'PATCH',
            headers: {'Content-Type': 'application/json', 'Authorization': localStorage.getItem('pbj_token')},
            body: JSON.stringify({oauth2: {providers: [
              {name: 'oidc'}, {name: 'github', clientId: 'github-client', clientSecret: 'github-test-secret'}
            ]}})
          });
          if (!response.ok) throw Error(await response.text());
        }
        """);
    // Refresh the collection catalog after creating it through the API.
    page.navigate("about:blank");
    page.navigate(baseUrl + "/_/#/collections/ui_ordered_oauth/schema");
    page.waitForSelector(".records-page");
    waitForCollectionRoute("ui_ordered_oauth");
    page.click("button[aria-label='Collection settings']");
    page.waitForSelector(".drawer-panel[aria-label='Edit ui_ordered_oauth']");
    page.click(".collection-modal-tabs button:has-text('Options')");
    page.waitForSelector(".oauth-provider-order li[data-provider='github']");
    page.locator(".oauth-provider-order li[data-provider='github'] button[aria-label='Move up']").click();
    assertEquals("github", page.locator(".oauth-provider-order li").first().getAttribute("data-provider"));
    var saved = page.waitForResponse(
        response -> "PATCH".equals(response.request().method()) && response.url().contains("/api/collections/"),
        () -> page.locator(".drawer-panel button[type='submit']").click());
    assertEquals(200, saved.status());
    page.waitForSelector(".drawer-panel[aria-label='Edit ui_ordered_oauth']",
        new Page.WaitForSelectorOptions().setState(WaitForSelectorState.DETACHED));
    page.waitForFunction("""
        async () => {
          const response = await fetch('/api/collections/ui_ordered_oauth/auth-methods');
          const methods = await response.json();
          return methods.oauth2.providers[0].name === 'github';
        }
        """);
    page.reload();
    page.waitForSelector(".records-page");
    waitForCollectionRoute("ui_ordered_oauth");
    page.click("button[aria-label='Collection settings']");
    page.waitForSelector(".drawer-panel[aria-label='Edit ui_ordered_oauth']");
    page.click(".collection-modal-tabs button:has-text('Options')");
    assertEquals("github", page.locator(".oauth-provider-order li").first().getAttribute("data-provider"));
  }

  @Test
  void testLoadOlderLogsKeepsTheFirstPageWhileNewLogsArrive() {
    bootstrapAndLogin("log-pagination@example.test");
    for (int i = 1; i <= 55; i++) {
      writePaginationLog(i);
    }
    String filter = URLEncoder.encode("message ~ '/fixture/log-page/'", StandardCharsets.UTF_8);
    page.navigate(baseUrl + "/_/#/logs?filter=" + filter);
    waitForLogRows(50);
    var messages = page.locator(".logs-table .log-message-text");
    List<String> firstPage = messages.allTextContents();
    assertEquals("GET /fixture/log-page/55", firstPage.get(0));

    for (int i = 56; i <= 60; i++) {
      writePaginationLog(i);
    }
    page.locator(".logs-page .load-more-row button").click();
    waitForLogRows(55);
    List<String> expanded = messages.allTextContents();
    assertEquals(firstPage, expanded.subList(0, 50));
    assertEquals(55L, expanded.stream().distinct().count());
    assertFalse(expanded.contains("GET /fixture/log-page/60"));

    // Visiting the page=2 hash directly starts a new snapshot, including new logs.
    page.reload();
    waitForLogRows(60);
    assertEquals("GET /fixture/log-page/60", messages.first().textContent());
    assertEquals("GET /fixture/log-page/1", messages.last().textContent());
  }

  private void writePaginationLog(int number) {
    server.store().recordActivityLog(
        "GET", "/fixture/log-page/" + number, 200, 1, null, Map.of(), "127.0.0.1");
  }

  private void waitForLogRows(int count) {
    page.waitForFunction("count => document.querySelectorAll('.logs-table tr.log-row').length === count", count);
  }

  @Test
  void testLogsChartReservesWidthForLargeValues() {
    bootstrapAndLogin("chart-axis@example.com");
    String hour = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS).toString();
    page.route("**/api/logs/stats**", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[{\"date\":\"" + hour + "\",\"total\":1000000}]")));
    page.navigate(baseUrl + "/_/#/logs");
    page.waitForSelector(".logs-chart-y-tick:has-text('1,000,000')");
    assertTrue((Boolean) page.evaluate("""
        () => {
          const axis = document.querySelector('.logs-chart-y').getBoundingClientRect();
          const plot = document.querySelector('.logs-chart-canvas').getBoundingClientRect();
          return axis.width >= 80 && axis.right < plot.left &&
            Array.from(document.querySelectorAll('.logs-chart-y-tick')).every(tick =>
              tick.getBoundingClientRect().left >= axis.left);
        }
        """));
  }

}
