import fetch from 'node-fetch';
import PocketBase from 'pocketbase';
import EventSource from 'eventsource';
import { createServer } from 'node:http';
import { once } from 'node:events';

// Since Node 16+, global fetch is usually available, but we use node-fetch to be safe if running on older nodes
if (!globalThis.fetch) {
    globalThis.fetch = fetch;
}
globalThis.EventSource = EventSource;

async function verifyCrossIpOAuth2(admin, baseUrl) {
    const callbackUrl = `${baseUrl}/api/oauth2-redirect`;
    const provider = createServer((request, response) => {
        const url = new URL(request.url, baseUrl);
        if (url.pathname === '/authorize' && url.searchParams.get('redirect_uri') === callbackUrl) {
            const redirect = new URL(callbackUrl);
            redirect.searchParams.set('state', url.searchParams.get('state'));
            redirect.searchParams.set('code', 'sdk-smoke-code');
            response.writeHead(302, { Location: redirect.href }).end();
        } else if (url.pathname === '/token' && request.method === 'POST') {
            request.resume();
            response.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify({
                access_token: 'sdk-smoke-access', token_type: 'Bearer', expires_in: 3600
            }));
        } else if (url.pathname === '/userinfo') {
            response.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify({
                sub: 'sdk-smoke-sub', email: 'cross-ip@example.com', email_verified: true, name: 'Cross IP'
            }));
        } else {
            response.writeHead(404).end();
        }
    });
    provider.listen(0, '127.0.0.1');
    await once(provider, 'listening');
    const providerUrl = `http://127.0.0.1:${provider.address().port}`;
    const client = new PocketBase(baseUrl);
    let timer;
    try {
        await admin.settings.update({ trustedProxy: { headers: ['X-SDK-Callback-IP'] } });
        await admin.collections.update('smoke_auth_collection', {
            createRule: "@request.context = 'oauth2'",
            oauth2: { enabled: true, mappedFields: { username: 'loginName' }, providers: [{
                name: 'oidc', clientId: 'sdk-smoke-client', clientSecret: 'sdk-smoke-fixture',
                authURL: `${providerUrl}/authorize`, tokenURL: `${providerUrl}/token`,
                userInfoURL: `${providerUrl}/userinfo`, scopes: ['openid', 'email', 'profile'], pkce: true
            }] }
        });
        let finishPopup, failPopup;
        const popup = new Promise((resolve, reject) => { finishPopup = resolve; failPopup = reject; });
        const auth = client.collection('smoke_auth_collection').authWithOAuth2({
            provider: 'oidc',
            urlCallback: url => {
                (async () => {
                    const ip = { 'X-SDK-Callback-IP': '203.0.113.20' };
                    const authorize = await fetch(url, { redirect: 'manual', signal: AbortSignal.timeout(5000) });
                    if (authorize.status !== 302) throw new Error(`Mock auth returned ${authorize.status}`);
                    const redirect = new URL(authorize.headers.get('location'));
                    const confirmation = await fetch(redirect, { headers: ip, signal: AbortSignal.timeout(5000) });
                    const form = await confirmation.text();
                    const key = form.match(/name="key" value="([^\"]+)"/)?.[1];
                    if (confirmation.status !== 200 || !key || !form.includes('Confirm authentication')) {
                        throw new Error('Cross-IP OAuth2 did not open a confirmation page');
                    }
                    const result = await fetch(`${callbackUrl}/confirm`, {
                        method: 'POST', headers: ip, signal: AbortSignal.timeout(5000),
                        body: new URLSearchParams({ state: redirect.searchParams.get('state'), key })
                    });
                    if (result.status !== 200 || !(await result.text()).includes('Authentication completed')) {
                        throw new Error('Cross-IP OAuth2 confirmation did not complete');
                    }
                })().then(finishPopup, failPopup);
            }
        });
        const timeout = new Promise((_, reject) => {
            timer = setTimeout(() => reject(new Error('Timed out waiting for SDK OAuth2 completion')), 15000);
        });
        const [result] = await Promise.race([Promise.all([auth, popup]), timeout]);
        if (!client.authStore.isValid || result.record.email !== 'cross-ip@example.com') {
            throw new Error('Official SDK did not complete the OAuth2 code exchange');
        }
        if (result.record.loginName !== 'crossip') {
            throw new Error('Expected OAuth2 username derived from the display name');
        }
        console.log('Official SDK cross-IP OAuth2 confirmation verified!');
    } finally {
        clearTimeout(timer);
        await client.realtime.unsubscribe();
        await new Promise(resolve => provider.close(resolve));
    }
}

async function run() {
    const args = process.argv.slice(2);
    if (args.length < 1) {
        console.error("Usage: node smoke.js <baseUrl>");
        process.exit(1);
    }

    const baseUrl = args[0];
    console.log(`Starting JS SDK smoke test against: ${baseUrl}`);

    const pb = new PocketBase(baseUrl);

    try {
        // 1. Create superuser via bootstrap (custom route)
        console.log("Bootstrapping superuser...");
        const bootstrapRes = await fetch(`${baseUrl}/api/bootstrap/superuser`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ email: 'smoke@example.com', password: 'password123' })
        });

        if (!bootstrapRes.ok && bootstrapRes.status !== 400) { // 400 if already bootstrapped
            throw new Error(`Failed to bootstrap: ${await bootstrapRes.text()}`);
        }

        // 2. Auth with password
        console.log("Authenticating...");
        const authData = await pb.collection('_superusers').authWithPassword('smoke@example.com', 'password123');
        console.log(`Authenticated as: ${authData.record.email}`);

        if (!pb.authStore.isValid) {
            throw new Error("SDK auth store rejected the returned auth token");
        }
        if (!pb.authStore.isSuperuser) {
            throw new Error("SDK auth store did not recognize the login as a superuser");
        }

        // PocketBase cookies may omit the record payload when size constrained.
        pb.authStore.save(authData.token, null);
        if (!pb.authStore.isSuperuser) {
            throw new Error("SDK auth store did not recognize the fixed superuser collection id without a record payload");
        }
        pb.authStore.save(authData.token, authData.record);

        // 3. Testing auth refresh
        console.log("Testing auth refresh...");
        const refreshData = await pb.collection('_superusers').authRefresh();
        if (!pb.authStore.isValid) {
            throw new Error("Token refresh invalidated the authStore");
        }

        console.log("Testing logout...");
        pb.authStore.clear();
        if (pb.authStore.isValid) {
            throw new Error("AuthStore clear did not log out the user");
        }

        // Re-authenticate for subsequent steps
        await pb.collection('_superusers').authWithPassword('smoke@example.com', 'password123');

        // 4. Create a collection with rules allowing guest CRUD and including a file field
        console.log("Creating collection...");
        try {
            await pb.collections.create({
                name: "smoke_test_collection",
                type: "base",
                createRule: "",
                listRule: "",
                viewRule: "",
                updateRule: "",
                deleteRule: "",
                schema: [
                    { name: "title", type: "text", required: true },
                    { name: "count", type: "number" },
                    { name: "avatar", type: "file", options: { maxSelect: 1, maxSize: 5242880 } }
                ]
            });
        } catch (e) {
            // Ignore if already exists, but we update rules to be sure
            if (e.status !== 400) {
                throw e;
            }
        }

        // Create auth collection for OAuth and OTP
        console.log("Creating auth collection for OAuth/OTP test...");
        try {
            await pb.collections.create({
                name: "smoke_auth_collection",
                type: "auth",
                fields: [
                    { name: "name", type: "text" },
                    { name: "loginName", type: "text" }
                ],
                oauth2: {
                    enabled: true,
                    providers: []
                }
            });
        } catch (e) {
            if (e.status !== 400) throw e;
        }

        // 5. Testing file upload & download & token
        console.log("Testing file upload...");
        const fileBlob = new Blob(["hello world"], { type: 'text/plain' });
        const fileRecord = await pb.collection('smoke_test_collection').create({
            title: "File Upload Test",
            count: 100,
            avatar: fileBlob
        });
        console.log(`File record created: ${fileRecord.id}, avatar: ${fileRecord.avatar}`);

        console.log("Testing file download URL...");
        const fileUrl = pb.files.getURL(fileRecord, fileRecord.avatar);
        console.log(`Downloading from URL: ${fileUrl}`);
        const fileDlRes = await fetch(fileUrl);
        if (!fileDlRes.ok) {
            throw new Error(`Failed to download uploaded file: ${fileDlRes.statusText}`);
        }
        const fileText = await fileDlRes.text();
        if (fileText !== "hello world") {
            throw new Error(`File content mismatch: expected "hello world", got "${fileText}"`);
        }

        console.log("Testing protected file token...");
        const fileToken = await pb.files.getToken();
        if (!fileToken) {
            throw new Error("Failed to get protected file token");
        }

        // 6. Testing batch CRUD & rollback
        console.log("Testing official pb.filter() with edge-case strings...");
        await pb.collection("smoke_test_collection").create({ title: "placeholder {:test} string", count: 123 });
        await pb.collection("smoke_test_collection").create({ title: "regular title", count: 456 });

        const notEmptyMatch = await pb.collection("smoke_test_collection").getList(1, 10, {
            filter: pb.filter("title != {:empty}", { empty: "" })
        });
        if (notEmptyMatch.items.length === 0) {
            throw new Error("pb.filter not-empty comparison failed");
        }

        const placeholderMatch = await pb.collection("smoke_test_collection").getList(1, 10, {
            filter: pb.filter("title ~ {:title}", { title: "{:test}" })
        });
        if (!placeholderMatch.items.some(it => it.title.includes("{:test}"))) {
            throw new Error("pb.filter placeholder literal match failed");
        }

        const repeatedPlaceholderMatch = await pb.collection("smoke_test_collection").getList(1, 10, {
            filter: pb.filter("title = {:title} || title = {:title}", { title: "regular title" })
        });
        if (!repeatedPlaceholderMatch.items.some(it => it.title === "regular title")) {
            throw new Error("pb.filter repeated placeholder replacement failed");
        }

        const escapedValue = 'quote " and slash \\';
        await pb.collection("smoke_test_collection").create({ title: escapedValue, count: 789 });
        const escapedMatch = await pb.collection("smoke_test_collection").getList(1, 10, {
            filter: pb.filter("title = {:title}", { title: escapedValue })
        });
        if (!escapedMatch.items.some(it => it.title === escapedValue)) {
            throw new Error("pb.filter quote/backslash escaping failed");
        }

        console.log("Testing batch create...");
        const batch = pb.createBatch();
        batch.collection('smoke_test_collection').create({ title: "Batch 1", count: 1 });
        batch.collection('smoke_test_collection').create({ title: "Batch 2", count: 2 });
        const batchResult = await batch.send();
        console.log("Batch Result is:", JSON.stringify(batchResult));
        if (!Array.isArray(batchResult) || batchResult.length !== 2) {
            throw new Error(`Batch send returned invalid responses, expected 2`);
        }

        console.log("Testing SearchProvider skipTotal contract...");
        const skipTotalPage = await pb.collection('smoke_test_collection').getList(1, 1, {
            sort: '+title',
            fields: 'id',
            skipTotal: true,
        });
        if (skipTotalPage.totalItems !== -1 || skipTotalPage.totalPages !== -1) {
            throw new Error(`skipTotal totals mismatch: ${skipTotalPage.totalItems}/${skipTotalPage.totalPages}`);
        }
        if (skipTotalPage.perPage !== 1 || skipTotalPage.items.length !== 1 || skipTotalPage.items[0].title !== undefined) {
            throw new Error("SearchProvider pagination, sorting, or fields selection did not match the SDK contract");
        }

        console.log("Testing batch rollback on failure...");
        const beforeList = await pb.collection('smoke_test_collection').getList(1, 50);
        const beforeCount = beforeList.items.length;

        const failBatch = pb.createBatch();
        failBatch.collection('smoke_test_collection').create({ title: "Rollback Item", count: 1000 });
        failBatch.collection('non_existent_collection').create({ name: "error" });

        try {
            await failBatch.send();
            throw new Error("Batch with error should have failed");
        } catch (e) {
            console.log("Batch failed as expected, checking rollback...");
            const afterList = await pb.collection('smoke_test_collection').getList(1, 50);
            if (afterList.items.length !== beforeCount) {
                throw new Error(`Batch failure did not rollback. Records changed from ${beforeCount} to ${afterList.items.length}`);
            }
            console.log("Batch rollback verified!");
        }

        // 7. Testing realtime SSE
        console.log("Testing realtime SSE...");
        let realtimeEventReceived = false;
        await pb.collection('smoke_test_collection').subscribe('*', (e) => {
            console.log(`[Realtime Event] Action: ${e.action}, Record: ${e.record.id}`);
            if (e.action === 'create' && e.record.title === "Realtime Test") {
                realtimeEventReceived = true;
            }
        });

        await pb.collection('smoke_test_collection').create({
            title: "Realtime Test",
            count: 999
        });

        // Wait for event delivery
        for (let i = 0; i < 30; i++) {
            if (realtimeEventReceived) {
                break;
            }
            await new Promise(r => setTimeout(r, 100));
        }

        if (!realtimeEventReceived) {
            throw new Error("Realtime SSE event not received");
        }
        console.log("Realtime SSE event verified!");
        pb.collection('smoke_test_collection').unsubscribe('*');

        // 8. Test the official SDK's all-in-one flow with a local mock identity provider.
        console.log("Testing listAuthMethods...");
        const authMethods = await pb.collection('smoke_auth_collection').listAuthMethods();
        if (!authMethods) {
            throw new Error("listAuthMethods failed to return data");
        }
        console.log("Auth methods returned successfully");
        await verifyCrossIpOAuth2(pb, baseUrl);

        // Cleanup
        console.log("Cleaning up created records...");
        const finalCheckList = await pb.collection('smoke_test_collection').getList(1, 50);
        for (const item of finalCheckList.items) {
            await pb.collection('smoke_test_collection').delete(item.id);
        }

        const nextPassword = 'Test-' + Date.now();
        const updated = await pb.collection('_superusers').update(pb.authStore.record.id, {
            password: nextPassword, passwordConfirm: nextPassword
        });
        if (!updated.tokenKeyChanged || pb.authStore.isValid || pb.authStore.token) {
            throw new Error("SDK did not clear the invalidated auth token after password change");
        }
        console.log("✅ JS SDK Smoke Test Passed!");
        process.exit(0);

    } catch (err) {
        console.error("❌ JS SDK Smoke Test Failed:", err);
        process.exit(1);
    }
}

run();
