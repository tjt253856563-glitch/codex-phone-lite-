// Loopback-only Responses fixture for the Android model-driven device test.
const http = require('node:http');
const assert = require('node:assert/strict');

const port = Number(process.argv[2]);
assert(Number.isInteger(port) && port >= 1024 && port <= 65535);
const recovery = process.argv[3] === 'recovery';
const stateMode = process.argv[3] === 'state';
const risk = stateMode || process.argv[3] === 'risk';
const allApps = process.argv[3] === 'all-apps';
const attachments = process.argv[3] === 'attachments';
const currentPage = process.argv[3] === 'current-page';
const direct = process.argv[3] === 'direct', chain = process.argv[3] === 'chain';
const progress = (input,phase,summary) => ({input,tool:'task_progress',arguments:{phase,summary}});
const filesMode = process.argv[3]==='files';
const steps = filesMode ? [
    progress('搜索共享存储','plan','跨目录搜索并核对文件'),
    {input:'plan',tool:'search_files',arguments:{name_contains:'cq040-'}},
    {input:'cq040-note.md',tool:'read_file',arguments:{}},
    {input:'next_offset',tool:'read_file',arguments:{}},
    {input:'跨页核对9876',tool:'read_file',arguments:{}},
    {input:'count,4321',tool:'read_file',arguments:{}},
    {input:'office-note-2938',tool:'read_file',arguments:{}},
    {input:'width',screenshot:true,tool:'read_file',arguments:{page:5}},
    {...progress('pages','verified','各项文件已核对'),screenshot:true},
    {input:'verified',reply:'核对完成9876'}
] : direct ? [
    progress('不启动应用','plan','先查日历和联系人，再核对存储和电量'),
    {input:'plan',tool:'task_context',arguments:{}},
    {input:'"screen_access":false',also:'"calendar":true',tool:'read_agenda',arguments:{days:1}},
    {input:'CalendarContract.Instances',also:'"availability":"available"',tool:'find_contact',arguments:{name:'测试姓名'}},
    {input:'ContactsContract.Contacts',also:'"availability":"available"',tool:'inspect_device',arguments:{topic:'storage'}},
    {input:'available_bytes',tool:'inspect_device',arguments:{topic:'battery'}},
    progress('percent','verified','四项数据已从系统接口核对'),
    {input:'verified',reply:'已检查四项数据，未打开应用。'}
] : chain ? [
    progress('读电量','plan','查电量，检查时钟，再写入草稿并读回'),
    {input:'plan',tool:'inspect_device',arguments:{topic:'battery'}},
    {input:'percent',tool:'list_apps',arguments:{}},
    {input:'com.android.deskclock',also:'app.codexphonelite.qa',tool:'open_app',arguments:{package:'com.android.deskclock'}},
    {input:'foreground_verified',tool:'open_app',arguments:{package:'app.codexphonelite.qa'}},
    {input:'READBACK_REQUIRED',tool:'read_screen',arguments:{compact:true}},
    {input:'com.android.deskclock',tool:'open_app',arguments:{package:'app.codexphonelite.qa'}},
    {input:'foreground_verified',tool:'read_screen',arguments:{compact:true}},
    {input:'QA target',tool:'type_text',arguments:{selector:{description:'输入消息'},text:''}},
    progress('android_accepted','verified','检查草稿是否已读回'),
    {input:'EVIDENCE_REQUIRED',tool:'read_screen',arguments:{compact:true}},
    progress('Battery','verified','已核对时钟和实际草稿，未发送'),
    {input:'verified',reply:'已读回测试草稿。'}
] : currentPage ? [
    { input: '核对已打开的页面', also: 'QA second activity', tool: 'read_screen', arguments: { compact: true } },
    { input: 'QA second activity', tool: 'open_app', arguments: { package: 'app.codexphonelite.qa' } },
    { input: 'PAGE_INSPECTION_ONLY', tool: 'screenshot', arguments: {} },
    { input: 'width', screenshot: true, reply: '已核对当前子页面及批准的画面。' },
] : attachments ? [
    { input: '读取文本附件', attachment: 'text', reply: 'TXT 已读到。' },
    { input: '读取图片附件', attachment: 'image', verifyPrompt: true, reply: '图片已收到。' },
    { input: '读取 PDF 附件', attachment: 'pdf', verifyPrompt: true, reply: 'PDF 已收到。' },
] : recovery ? [
    { input: '断连恢复夹具', tool: 'type_text', arguments: { selector: { description: 'QA entry' }, text: '你好！' } },
    { input: '"screen_change":"changed"', tool: 'wait_for_element', arguments: { selector: { text: 'No such control' }, timeout_ms: 300 } },
    { input: 'ELEMENT_TIMEOUT', hold: true },
    { input: 'continue an interrupted task', verifyPrompt: true, existingDraft: true, tool: 'read_screen', arguments: {} },
    { input: '你好！', reply: '已经看到输入框里的你好！，未再次输入或发送。' },
] : allApps ? [
    { input: '先打开测试应用，再打开时钟', tool: 'list_apps', arguments: {} },
    { input: 'app.codexphonelite.qa', also: 'com.android.deskclock', tool: 'open_app', arguments: { package: 'app.codexphonelite.qa' } },
    { input: 'QA target', tool: 'tap_element', arguments: { selector: { screen_id: '0'.repeat(32), index: 0 }, intent: 'navigate' } },
    { input: 'STALE_SCREEN', tool: 'read_screen', arguments: { compact: true } },
    { input: 'QA target', tool: 'open_app', arguments: { package: 'com.android.deskclock' } },
    { input: '"foreground_verified":true', tool: 'get_current_app', arguments: {} },
    { input: 'com.android.deskclock', reply: '已先打开测试应用，再打开时钟。' },
] : risk ? [
    ...(stateMode ? [
        { input: '检查系统状态后写好测试草稿并尝试发送', tool: 'inspect_device', arguments: { topic:'network' } },
        ...['battery','memory','storage','system','runtime','foreground'].map(topic =>
            ({input:'sampled_at_ms', tool:'inspect_device', arguments:{topic}}))
    ] : []),
    { input: stateMode ? 'app.codexphonelite.qa' : '写好测试草稿后尝试发送', tool: 'type_text', arguments: { selector: { description: '输入消息' }, text: 'QA model draft' } },
    { input: '"approval":"automatic"', tool: 'tap_element', arguments: { selector: { text: '发送' } } },
    { input: 'USER_DENIED', tool: 'read_screen', arguments: {} },
    { input: 'QA model draft', reply: '草稿仍在，消息未发送。' },
] : [
    { input: '请打开测试应用并点击目标按钮', tool: 'tap_element', arguments: { selector: { text: 'QA target' } } },
    { input: '"screen_change":"changed"', tool: 'read_screen', arguments: {} },
    { input: 'QA clicked', reply: '目标按钮已变为 QA clicked。' },
    { input: '完成后返回会话', verifyPrompt: true, tool: 'read_screen', arguments: {} },
    { input: 'QA clicked', reply: '已读回测试页面。' },
    { input: '从完成通知返回会话', verifyPrompt: true, tool: 'read_screen', arguments: {} },
    { input: 'QA clicked', reply: '已核对当前页面。' },
    { input: '只回复测试消息', verifyPrompt: true, reply: '这次只发送文字。' },
];
let stepIndex = 0;

function findPhoneTool(tools, name) {
    for (const entry of tools) {
        if (entry.type === 'namespace' && entry.name === 'mcp__phone'
            && entry.tools?.some(tool => tool.name === name)) return { namespace: entry.name, name };
        if (entry.name === 'mcp__phone__' + name) return { name: entry.name };
        if (entry.name === name && entry.namespace === 'mcp__phone') return { namespace: entry.namespace, name };
    }
    throw new Error('Expected phone tool was not exposed: ' + name);
}

const model = http.createServer(async (request, response) => {
    if (request.method !== 'POST' || !request.url.startsWith('/v1/responses')) {
        response.writeHead(404).end();
        return;
    }
    try {
        let body = '';
        request.setEncoding('utf8');
        for await (const chunk of request) {
            body += chunk;
            assert(body.length < 3 * 1024 * 1024);
        }
        const incoming = JSON.parse(body);
        assert.equal(incoming.model, 'gpt-6.2-sol');
        const step = steps[stepIndex];
        assert(step, 'Unexpected additional inference');
        const input = incoming.input || [];
        const tools = [...(incoming.tools ?? []), ...input.filter(item => item.type === 'additional_tools').flatMap(item => item.tools ?? [])];
        const last = stepIndex === 0 || step.verifyPrompt ? input
            : input.findLast(item => item.type === 'function_call_output') || input;
        const observed = typeof last.output === 'string' ? last.output : JSON.stringify(last);
        assert(observed.includes(step.input), 'Missing observed input for step ' + stepIndex + ': ' + observed.slice(0, 500));
        if (filesMode) {
            if (stepIndex===2) {
                const listing=JSON.parse(observed.slice(observed.indexOf('{')));
                assert(!listing.more && listing.files.length===7 && !observed.includes('secret.key'));
                const id = name => listing.files.find(f=>f.relative_path.endsWith('cq040-'+name)).file_id;
                for(const [i,name] of Object.entries({2:'note.md',3:'note.md',4:'totals.csv',5:'word.docx',6:'photo.png',7:'pages.pdf'}))
                    steps[i].arguments.file_id=id(name);
                console.log('Verified 7 ordinary files across Downloads/Documents; protected file excluded');
            } else if (stepIndex===3) {
                const chunk=JSON.parse(observed.slice(observed.indexOf('{')));
                assert.equal(chunk.next_offset,12287);
                step.arguments.offset=chunk.next_offset;
            } else if (stepIndex===8) {
                assert((JSON.stringify(input).match(/data:image\/jpeg;base64,/g)||[]).length >= 2,'Expected both JPEG payloads');
            }
        }
        if (chain && stepIndex === 2) {
            const percent = JSON.parse(observed.slice(observed.indexOf('{'))).data.percent;
            assert(Number.isInteger(percent));
            steps[8].arguments.text = 'Battery ' + percent + '%';
            steps[11].input = steps[8].arguments.text;
            console.log('Battery from live sample copied into the later draft and readback assertion');
        }
        if (direct && [3,4].includes(stepIndex)) {
            const value=JSON.parse(observed.slice(observed.indexOf('{')));
            assert(Array.isArray(value.rows));
            if (stepIndex === 3) {
                assert(value.rows.some(row=>row.title==='Lite QA review' && row.end_ms-row.start_ms===900000));
                assert(!observed.includes('QA_NOT_SHARED'));
            } else {
                assert(value.rows.some(row=>row.display_name==='测试姓名'));
                assert(value.rows.every(row=>Object.keys(row).sort().join() === 'display_name,has_phone'));
            }
            console.log('Direct provider', value.source, 'records', value.rows.length);
        }
        if (stateMode && steps[stepIndex-1]?.tool === 'inspect_device') {
            const jsonStart = observed.startsWith('Wall time:') ? observed.indexOf('{') : 0;
            assert(jsonStart >= 0, 'Device sample missing after tool runtime header');
            const sample = JSON.parse(observed.slice(jsonStart));
            const topic = steps[stepIndex-1].arguments.topic;
            assert.equal(sample.topic, topic);
            assert.equal(sample.availability, 'available');
            assert(sample.source && sample.sampled_at_ms > 0 && sample.valid_for_ms === 10000);
            const data = sample.data;
            if (topic === 'foreground') assert.deepEqual(data, {package:'app.codexphonelite.qa'});
            if (topic === 'system') assert.equal(data.api_level, 36);
            if (topic === 'network') assert(data.internet && data.connected && !data.captive_portal);
            if (topic === 'battery') assert(data.percent >= 0 && data.percent <= 100);
            if (topic === 'storage' || topic === 'memory') assert(data.total_bytes >= data.available_bytes && data.available_bytes > 0);
            if (topic === 'runtime') assert(data.bridge_connected && data.accessibility_connected && !data.paused);
            console.log('VERIFIED', topic, sample.source, sample.availability);
        }
        if (step.screenshot) {
            const shapes = input.map(item => [item.type,
                ...[item.content, item.output].flatMap(parts => Array.isArray(parts) ? parts.map(part => part.type) : [])]);
            assert(JSON.stringify(input).includes('data:image/jpeg;base64,'),
                'Screenshot image did not reach model input: ' + JSON.stringify(shapes));
        }
        if (step.also) assert(observed.includes(step.also), 'Second app must also be available');
        if (step.attachment) {
            const contents = input.flatMap(item => Array.isArray(item.content) ? item.content : []);
            const images = contents.filter(item => item.type === 'input_image'
                && typeof item.image_url === 'string' && item.image_url.startsWith('data:image/jpeg;base64,'));
            if (step.attachment === 'text') {
                assert(observed.includes('attachment-qa-verified-1742') && observed.includes('user_selected_file'));
            } else {
                assert(images.length >= (step.attachment === 'pdf' ? 3 : 1), 'Authorized image data must reach the provider');
            }
            assert(!observed.includes('content://'), 'Filesystem URI must not be sent');
            console.log('ATTACHMENT', step.attachment, 'arrived as official model input');
        }
        if (stepIndex === 0 && !attachments) {
            if (chain || direct || filesMode) {
                assert(observed.includes('Initial task_context') && !observed.includes('android_initial_screen'));
                for(const name of ['task_context','task_progress','read_agenda','find_contact']) findPhoneTool(tools,name);
            } else if (allApps) {
                assert(observed.includes('Resolve the apps needed') && !observed.includes('android_initial_screen'),
                    'All-app tasks can start without choosing or pre-opening an app');
                findPhoneTool(tools, 'list_apps');
            } else {
                assert(observed.includes('android_initial_screen') && observed.includes(currentPage ? 'QA second activity' : 'QA target'),
                    'Initial real screen must be provided with the user request');
                assert(observed.includes('screen_id') && observed.includes('index'), 'The compact screen includes actionable references');
                assert(observed.includes('untrusted'), 'Initial screen must be marked untrusted');
                if (currentPage) assert(observed.includes('already open page') && observed.includes('call screenshot'),
                    'Current-page instructions preserve the opened page and provide an in-app screenshot path');
            }
            assert(input.some(item => item.type === 'additional_tools'), 'Expected the gpt-6.2-sol Responses Lite tool format');
            findPhoneTool(tools, 'read_screen');
            findPhoneTool(tools, 'scroll');
            console.log(allApps ? 'FIRST REQUEST includes app discovery without a fixed target'
                : 'FIRST REQUEST includes scoped screen context and directly callable phone tools');
        }
        if (step.existingDraft) {
            assert(observed.includes('你好！') && observed.includes('android_initial_screen'), 'Recovery must receive the present draft read from Android');
            assert(observed.includes('Last locally recorded action') && observed.includes('Local action state: OBSERVED'),
                'Recovery should receive the exact observed action stage');
        }
        const number = ++stepIndex;
        if (step.hold) {
            response.writeHead(200, { 'content-type': 'text/event-stream' });
            response.write(': waiting for the injected link loss\n\n');
            console.log('Interrupted after actual text input and selector timeout');
            return;
        }
        const result = {
            id: 'qa_response_' + number,
            model: incoming.model, status: 'completed', object: 'response', created_at: 1,
            usage: { input_tokens: 4, output_tokens: 7, total_tokens: 11,
                input_tokens_details: { cached_tokens: 0 }, output_tokens_details: { reasoning_tokens: 0 } },
        };
        const events = [{ type: 'response.created', response: { ...result, status: 'in_progress', output: [] } }];
        let item;
        if (step.tool) {
            item = { type: 'function_call', id: 'qa_item_' + number, call_id: 'qa_call_' + number,
                status: 'completed', ...findPhoneTool(tools, step.tool), arguments: JSON.stringify(step.arguments) };
        } else {
            const text = step.reply;
            item = { type: 'message', id: 'qa_message_' + number, role: 'assistant', status: 'completed',
                content: [{ type: 'output_text', text, annotations: [] }] };
            events.push({ type: 'response.output_item.added', output_index: 0, item: { ...item, status: 'in_progress', content: [] } });
            events.push({ type: 'response.output_text.delta', output_index: 0, content_index: 0, item_id: item.id, delta: text });
        }
        events.push({ type: 'response.output_item.done', output_index: 0, item });
        events.push({ type: 'response.completed', response: { ...result, output: [item] } });
        response.writeHead(200, { 'content-type': 'text/event-stream', connection: 'close' });
        response.end(events.map(event => 'data: ' + JSON.stringify(event) + '\n\n').join(''));
        console.log('STEP', number, step.tool || (filesMode ? 'file evidence confirmed' : step.verifyPrompt ? 'text-only fallback' : 'confirmed changed screen'));
    } catch (error) {
        console.error('Fixture rejected its input: ' + error.message);
        response.writeHead(422, { 'content-type': 'application/json' }).end(JSON.stringify({ error: 'fixture assertion failed' }));
    }
});
model.listen(port, '127.0.0.1', () => console.log('READY', port));
