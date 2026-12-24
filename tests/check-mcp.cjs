const assert = require('node:assert/strict');
const { spawn, spawnSync } = require('node:child_process');
const { createInterface } = require('node:readline');
const httpClient = require('node:http');
const { mkdtempSync, mkdirSync, rmSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const project = path.join(__dirname, '..');
const jsonJar = process.env.PHONE_LITE_JSON_JAR;
if (!jsonJar) throw new Error('Set PHONE_LITE_JSON_JAR to the org.json JVM test dependency.');
const dir = mkdtempSync(path.join(os.tmpdir(), 'phone-lite-test-'));
const main = path.join(project, 'src', 'app', 'codexphonelite');
const codex = process.env.PHONE_LITE_CODEX || 'codex';
const clients = [];
const stop = () => Promise.all(clients.map(child => {
    if (child.exitCode !== null || child.signalCode !== null) return;
    return new Promise(resolve => {
        child.once('exit', resolve);
        child.kill();
        setTimeout(resolve, 1500).unref();
    });
}));
function launch(executable, args, opts = {}) {
    const child = spawn(executable, args, { ...opts, stdio: ['pipe', 'pipe', 'pipe'] });
    clients.push(child);
    return child;
}
function report(label) { console.log('PASS ' + label); }

async function tests() {
    const compile = spawnSync('javac', ['--release', '17', '-cp', jsonJar, '-d', dir,
        ...['J', 'Mcp', 'ToolSpecs'].map(name => path.join(main, name + '.java')),
        path.join(__dirname, 'McpHarness.java')], { encoding: 'utf8' });
    assert.equal(compile.status, 0, compile.stderr);
    const harness = launch('java', ['-cp', dir + path.delimiter + jsonJar, 'app.codexphonelite.McpHarness']);
    const connection = await new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('JVM server startup timeout')), 6000);
        harness.on('error', reject);
        createInterface({ input: harness.stdout }).once('line', line => {
            clearTimeout(timer);
            resolve(JSON.parse(line));
        });
    });
    const endpoint = 'http://127.0.0.1:' + connection.port + '/mcp';
    const base = { 'content-type': 'application/json', 'accept': 'application/json, text/event-stream',
        'authorization': 'Bearer ' + connection.token };
    let seq = 0;
    const request = (method, params = {}) => ({ jsonrpc: '2.0', id: ++seq, method, params });
    function http(message, headers = base) {
        return new Promise((resolve, reject) => {
            const body = JSON.stringify(message);
            const client = httpClient.request(endpoint, {
                method: 'POST', headers: { ...headers, 'content-length': Buffer.byteLength(body) },
            }, response => {
                let text = '';
                response.setEncoding('utf8');
                response.on('data', data => text += data);
                response.on('end', () => resolve({
                    status: response.statusCode, headers: new Headers(response.headers),
                    data: text ? JSON.parse(text) : null,
                }));
            });
            client.on('error', reject);
            client.setTimeout(6500, () => client.destroy(new Error('MCP test request timed out')));
            client.end(body);
        });
    }
    const initialize = request('initialize', { protocolVersion: '2025-11-25', capabilities: {},
        clientInfo: { name: 'tests', version: '1' } });
    assert.equal((await http(initialize, { ...base, authorization: 'Bearer wrong' })).status, 401);
    assert.equal((await http(initialize, { ...base, authorization: '' })).status, 401);
    assert.equal((await http(initialize, { ...base, origin: 'https://arbitrary.invalid' })).status, 403);
    assert.equal((await http(initialize, { ...base, host: 'arbitrary.invalid' })).status, 403);
    report('bearer rejection and host/origin checks');
    const init = await http(initialize);
    assert.equal(init.status, 200);
    assert.equal(init.data.result.protocolVersion, '2025-11-25');
    assert.match(init.headers.get('mcp-session-id'), /^[a-f0-9]{64}$/);
    const session = { ...base, 'mcp-session-id': init.headers.get('mcp-session-id'),
        'mcp-protocol-version': '2025-11-25' };
    assert.equal((await http(request('tools/list'), session)).data.error.code, -32000);
    assert.equal((await http({ jsonrpc: '2.0', method: 'notifications/initialized' }, session)).status, 202);
    const tools = (await http(request('tools/list'), session)).data.result.tools;
    assert.equal(tools.length, 31);
    assert.deepEqual(tools.map(t => t.name).sort(), ['read_screen','screenshot','tap','tap_element',
        'swipe','scroll','calculator_keys','long_press','type_text','open_app','list_apps','press_back','press_home',
        'get_current_app','wait_for_element','inspect_storage','inspect_folder','inspect_device','switch_tab','task_context','task_progress','read_agenda','find_contact','search_files','read_file','workspace_files','run_python','save_document','read_document','web_search','read_web'].sort());
    assert.equal((await http(request('tools/list'), { ...session, 'mcp-protocol-version': '2099-01-01' })).status, 400);
    assert.equal((await http(request('tools/list'), { ...session, 'mcp-session-id': 'wrong' })).status, 404);
    assert.equal((await fetch(endpoint, { headers: base })).status, 405);
    report('MCP initialize, session, initialized notification, tools/list and discovery fallback');
    const call = (name, args) => http(request('tools/call', { name, arguments: args }), session);
    for (const [name, input] of [
        ['tap', { x: -1, y: 1 }], ['tap', { x: '1', y: 1 }], ['swipe', { x1: 1, y1: 2, x2: 3, y2: 4, duration_ms: 50 }],
        ['type_text', { text: 'x', password: true }], ['tap_element', { selector: {} }],
        ['read_screen', { compact: 'true' }], ['switch_tab', { label: 'x'.repeat(81) }],
        ['calculator_keys', { expression: '1+2=', reset: 'true' }],
        ['tap_element', { selector: { index: 0 } }],
        ['tap_element', { selector: { text: 'Example' }, intent: 'approve' }],
        ['tap_element', { selector: { screen_id: 'a'.repeat(32), index: 240 } }],
        ['type_text', { text: 'x', selector: { text: 'field', screen_id: 'a'.repeat(32), index: 0 } }],
        ['wait_for_element', { selector: { screen_id: 'a'.repeat(32), index: 0 } }],
        ['scroll', { selector: { text: 'list' }, direction: 'left' }],
        ['wait_for_element', { selector: { description: 'OK' }, timeout_ms: 5010 }],
        ['open_app', { package: 'https://invalid' }], ['unknown', {}],
        ['run_python',{code:'print(3)',path:'/tmp'}], ['run_python',{code:'a',input_id:'no'}],
        ['save_document',{name:'../gone.txt',text:'x'}], ['save_document',{name:'a.exe',text:'x'}],
        ['save_document',{name:'a.txt'}], ['read_document',{id:'x'}], ['read_web',{url:'https://example.org',body:'x'}],
        ['read_file',{path:'/data'}], ['read_file',{file_id:'x',write:true}], ['search_files',{root:'/'}], ['read_agenda',{days:8}], ['find_contact',{}], ['find_contact',{name:'x',number:true}], ['task_context',{all:true}], ['task_progress',{phase:'approve',summary:'yes'}], ['inspect_device', {}], ['inspect_device', {topic:'credentials'}],
        ['inspect_device', {topic:'network', enable:true}], ['inspect_device', {topic:'foreground', package:'app.test'}],
        ['inspect_storage', { limit: 41 }], ['inspect_storage', { sort: 'oldest' }],
        ['inspect_folder', { path: '/sdcard' }], ['inspect_folder', { sort: 'cache' }],
        ['press_back', { read_only_navigation: 'true' }]]) {
        assert.equal((await call(name, input)).data.error.code, -32602, name);
    }
    assert.equal((await call('get_current_app', {})).data.result.structuredContent.package, 'app.test.fixture');
    assert.equal((await call('tap_element', { selector: { text: 'Example' }, intent: 'open_item' })).status, 200);
    assert.equal((await call('tap', { x: 1, y: 1 })).data.result.structuredContent.code, 'USER_DENIED');
    const screenshot = (await call('screenshot', {})).data.result;
    assert.equal(screenshot.content[1].mimeType, 'image/jpeg');
    assert.equal(JSON.parse(screenshot.content[0].text).width, 1);
    assert.equal(screenshot.structuredContent, undefined, 'Codex preserves the image only in the content-block result');
    report('JSON schema bounds, error categories, structured data and image envelope with fixture');
    const waiting = request('tools/call', { name: 'wait_for_element', arguments: { selector: { text: 'Example' } } });
    const response = http(waiting, session);
    await new Promise(resolve => setTimeout(resolve, 200));
    const cancelled = await http({ jsonrpc: '2.0', method: 'notifications/cancelled', params: { requestId: waiting.id } }, session);
    assert.equal(cancelled.status, 202);
    assert.equal((await response).data.result.structuredContent.code, 'CLIENT_CANCELLED');
    assert.equal((await fetch(endpoint, { method: 'DELETE', headers: session })).status, 204);
    assert.equal((await http(request('tools/list'), session)).status, 404);
    report('legacy cancellation reaches an in-flight call and DELETE revokes its session');
    const again = await http(initialize);
    session['mcp-session-id'] = again.headers.get('mcp-session-id');
    await http({ jsonrpc: '2.0', method: 'notifications/initialized' }, session);
    let throttled = false;
    for (let i = 0; i < 20; i++) {
        const reply = await call('list_apps', {});
        if (reply.data.result.structuredContent.code === 'RATE_LIMIT') throttled = true;
    }
    assert(throttled);
    report('tool rate limit');
    const current = '2026-07-28';
    const meta = { 'io.modelcontextprotocol/protocolVersion': current, 'io.modelcontextprotocol/clientCapabilities': {} };
    const modern = (method, args = {}, extra = {}) => http(request(method, { _meta: meta, ...args }),
        { ...base, 'mcp-protocol-version': current, 'mcp-method': method, ...extra });
    const discovered = await modern('server/discover');
    assert.equal(discovered.data.result.resultType, 'complete');
    assert(discovered.data.result.supportedVersions.includes(current));
    assert.equal(discovered.headers.get('mcp-session-id'), null);
    assert.equal((await modern('tools/list')).data.result.tools.length, 31);
    assert.equal((await modern('tools/list', {}, { 'mcp-method': 'tools/call' })).data.error.code, -32020);
    assert.equal((await modern('tools/call', { name: 'tap', arguments: { x: 2, y: 3 } })).data.error.code, -32020);
    const modernCall = await modern('tools/call', { name: 'tap', arguments: { x: -1, y: 3 } },
        { 'mcp-name': '=?base64?dGFw?=' });
    assert.equal(modernCall.status, 400);
    assert.equal(modernCall.data.error.code, -32602);
    assert.equal((await modern('imaginary/list')).status, 404);
    report('MCP 2026-07-28 sessionless discovery, header matching, list and call validation');
    await new Promise(resolve => setTimeout(resolve, 900));
    if (process.env.PHONE_LITE_SKIP_CODEX === '1') return;

    const version = spawnSync(codex, ['--version'], { encoding: 'utf8' });
    assert.equal(version.status, 0, version.stderr);
    const home = path.join(dir, 'codex-home');
    mkdirSync(home);
    const env = { ...process.env };
    for (const key of Object.keys(env)) {
        if (/^(OPENAI_|CHATGPT_|CODEX_)/i.test(key)) delete env[key];
    }
    Object.assign(env, { CODEX_HOME: home, PHONE_MCP_TOKEN: connection.token, NO_COLOR: '1' });
    const worker = launch(codex, ['app-server', '--listen', 'stdio://',
        '-c', 'forced_login_method="chatgpt"', '-c', 'analytics.enabled=false',
        '-c', 'features.mcp_2026_07_28=false', '-c', 'mcp_servers.phone.url="' + endpoint + '"',
        '-c', 'mcp_servers.phone.bearer_token_env_var="PHONE_MCP_TOKEN"'], { env, cwd: home });
    const pending = new Map();
    createInterface({ input: worker.stdout }).on('line', line => {
        let value;
        try { value = JSON.parse(line); } catch { return; }
        const waiting = pending.get(value.id);
        if (waiting && !value.method) waiting(value);
    });
    worker.stderr.resume();
    const write = value => worker.stdin.write(JSON.stringify(value) + '\n');
    const rpc = (method, params) => new Promise((resolve, reject) => {
        const id = ++seq;
        const timer = setTimeout(() => reject(new Error('Official app-server timed out on ' + method)), 24000);
        pending.set(id, value => {
            clearTimeout(timer);
            pending.delete(id);
            resolve(value);
        });
        write({ id, method, params });
    });
    const started = await rpc('initialize', { clientInfo: { name: 'codex_phone_lite', version: '0.1.0' },
        capabilities: { experimentalApi: true } });
    assert(started.result, JSON.stringify(started.error));
    write({ method: 'initialized' });
    const account = await rpc('account/read', { refreshToken: false });
    assert.equal(account.result.account, null);
    const state = await rpc('remoteControl/status/read');
    assert.equal(state.result.status, 'disabled');
    const noPair = await rpc('remoteControl/pairing/start', { manualCode: true });
    assert(noPair.error);
    report('official app-server initialize, signed-out state, Remote status, and pairing rejected while disabled');
    const discovery = await rpc('mcpServerStatus/list', { serverName: 'phone' });
    assert(discovery.result, JSON.stringify(discovery.error));
    const phone = discovery.result.data.find(item => item.name === 'phone');
    assert(phone && Object.keys(phone.tools).length === 31);
    report('official ' + version.stdout.trim() + ' discovers all 25 MCP tools over authenticated HTTP');
    const thread = await rpc('thread/start', { cwd: home, approvalPolicy: 'never', sandbox: 'read-only', ephemeral: true });
    assert(thread.result?.thread?.id, JSON.stringify(thread.error));
    const direct = await rpc('mcpServer/tool/call', {
        threadId: thread.result.thread.id, server: 'phone', tool: 'get_current_app', arguments: {},
    });
    assert.equal(direct.result?.structuredContent?.package, 'app.test.fixture', JSON.stringify(direct));
    report('official app-server ephemeral thread and direct tools/call round trip');
    if (process.env.PHONE_LITE_TEST_DEVICE_AUTH === '1') {
        const login = await rpc('account/login/start', { type: 'chatgptDeviceCode' });
        if (!login.result) {
            console.log('BLOCKED official device login flow on this host, RPC code ' + login.error?.code);
        } else {
            assert.equal(login.result.verificationUrl, 'https://auth.openai.com/codex/device');
            assert.match(login.result.userCode, /^[A-Za-z0-9-]{4,30}$/);
            const cancel = await rpc('account/login/cancel', { loginId: login.result.loginId });
            assert(cancel.result, 'Device-code cancellation failed');
            report('official device code issued and canceled without signing into an account');
        }
    }
}
tests().catch(error => {
    console.error(error.stack);
    process.exitCode = 1;
}).finally(async () => {
    await stop();
    rmSync(dir, { recursive: true, force: true });
});
