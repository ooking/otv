'use strict';

// 订阅链接和代理凭证永远不会包含在状态快照中。
const $ = selector => document.querySelector(selector);
const content = $('#content'), sheet = $('#sheet'), body = $('#sheet-body'), batchBar = $('#batch-bar');
const tabs = {youtube:'YouTube', home:'首页', channels:'频道', manage:'频道管理', groups:'分组管理', guide:'节目表', feeds:'订阅', proxy:'订阅', settings:'设置'};
const policies = {auto:'自动选择', direct:'仅直连', proxy:'仅代理'};
const [ticket, initial] = location.hash.slice(1).split('/');
history.replaceState(null, '', '/');
let auth = '', state, tab = 'home', busy = false, ended = false;
let filter = 'all', query = '', limit = 80, toastTimer, lastFocus;
let picking = false, pickedIds = new Set();
let writeChain = Promise.resolve();

function el(tag, cls, text) {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text !== undefined) node.textContent = text;
    return node;
}
function append(parent, ...children) { parent.append(...children); return parent; }
function list(...children) { return append(el('div','list'),...children); }
function otvLoading(message='', centered=false) {
    const view = el('span', centered ? 'otv-loading centered' : 'otv-loading');
    const logo = append(el('span','otv-logo'),el('i'));
    logo.setAttribute('aria-hidden','true');
    view.append(logo);
    if (message) view.append(message);
    if (centered) view.setAttribute('role','status');
    return view;
}
function title(text) { return el('h2','',text); }
function foot(text) { return el('p','foot',text); }
function row(text, sub, fn, value, cls='') {
    const line = el(fn ? 'button' : 'div', 'item ' + cls);
    if (fn) line.type = 'button';
    const label = el('span','txt',text);
    if (sub) label.append(el('span','sub',sub));
    line.append(label);
    if (value) line.append(append(el('span','val'),value));
    if (fn) {
        line.onclick = fn;
        if (!cls) line.append(el('span','chev','›'));
    }
    return line;
}
function field(text,value='',placeholder='',type='text') {
    const input = el('input',type === 'url' ? 'url' : '');
    Object.assign(input,{value,placeholder,type,autocomplete:'off',spellcheck:false,
        autocapitalize:'none',maxLength:type==='url'?4096:160});
    input.setAttribute('autocorrect','off');
    const error = el('span','field-error');
    error.hidden = true;
    input.addEventListener('input', () => { error.hidden = true; input.removeAttribute('aria-invalid'); });
    const label = el('label', type==='url' ? 'item field' : 'item');
    append(label,el('span','',text),input,error);
    return {
        label, input,
        setError(msg) {
            error.textContent = msg;
            error.hidden = !msg;
            if (msg) { input.setAttribute('aria-invalid','true'); input.focus(); }
            else input.removeAttribute('aria-invalid');
        }
    };
}
function toggle(text,value,fn) {
    const input = el('input','switch');
    input.type = 'checkbox';
    input.checked = !!value;
    if (fn) input.onchange = () => {
        const next = input.checked;
        input.checked = !next;
        fn(next, input);
    };
    const label = append(el('label','item'),el('span','txt',text),input);
    return {label,input};
}
function picker(text,options,current,fn) {
    const line = row(text,null,null,options[current] || '请选择');
    const select = el('select');
    select.setAttribute('aria-label',text);
    for (const [key,label] of Object.entries(options)) select.add(new Option(label,key,false,key===String(current)));
    select.onchange = () => fn(select.value);
    line.append(select);
    return line;
}
function toast(text,loading=false) {
    clearTimeout(toastTimer);
    const box = $('.toast');
    if (loading && text) box.replaceChildren(otvLoading(text));
    else box.textContent = text;
    box.classList.toggle('on',!!text);
    if (!loading) toastTimer = setTimeout(() => box.classList.remove('on'),2800);
}
function show(text,button,fn,...children) {
    openSheet({title:text, button, onDone:fn, children});
}
function subShow(backFn,text,button,fn,...children) {
    openSheet({title:text, button, onDone:fn, onBack:backFn, children});
}
function openSheet({title:text, button, onDone, onBack, children}) {
    probes.stop();
    if (sheet.hidden) lastFocus = document.activeElement;
    $('#sheet-title').textContent = text;
    $('#done').textContent = button || '完成';
    $('#done').onclick = onDone || dismiss;
    const cancelBtn = $('#cancel');
    if (onBack) {
        cancelBtn.textContent = '‹ 返回';
        cancelBtn.disabled = false;
        cancelBtn.onclick = () => { if (!busy) onBack(); };
    } else if (onDone) {
        cancelBtn.textContent = '取消';
        cancelBtn.disabled = false;
        cancelBtn.onclick = () => { if (!busy) dismiss(); };
    } else {
        cancelBtn.textContent = '';
        cancelBtn.disabled = true;
        cancelBtn.onclick = null;
    }
    body.replaceChildren(...children);
    sheet.hidden = false;
    document.body.classList.add('modal');
    $('.sheet').scrollTop = 0;
    requestAnimationFrame(() => sheet.classList.add('open'));
}
function dismiss() {
    probes.stop();
    sheet.classList.remove('open');
    sheet.hidden = true;
    body.replaceChildren();
    $('#done').onclick = null;
    document.body.classList.remove('modal');
    if (lastFocus?.isConnected) lastFocus.focus({preventScroll:true});
}
$('.scrim').onclick = () => { if (!busy) dismiss(); };
document.addEventListener('keydown',e => { if (e.key==='Escape' && !busy && !sheet.hidden) dismiss(); });

async function pair(key) {
    const grant = await api('pair',{},key);
    auth = grant.session;
    try { localStorage.setItem('otv',auth); } catch {}
}
function desktopTipCard() {
    const card = el('div','tip-card');
    card.append(
        el('h4','','下次如何快速打开？'),
        el('p','','1. 可随时在手机浏览器地址栏输入当前地址 '),
        el('p','','2. 也可在浏览器菜单中选择「添加到主屏幕 / 创建桌面快捷方式」放到手机桌面。'),
        el('p','','注：局域网 HTTP 网页不支持安装为应用，只能添加桌面快捷方式；若电视 IP 变化请重新输入新地址或扫码。')
    );
    const code = el('code','',location.origin);
    card.children[1].append(code,' 直接访问。');
    return card;
}
function end() {
    ended = true;
    probes.clear();
    clearTimeout(homeTimer);
    clearBatch();
    state = null;
    try { if (localStorage.getItem('otv')===auth) localStorage.removeItem('otv'); } catch {}
    auth = '';
    dismiss();
    $('#edit').hidden = true;
    $('nav').hidden = $('#session').hidden = true;
    $('#title').textContent = 'OTV';
    $('#model').textContent = '尚未连接电视';
    const code = field('6 位配对码','','输入电视屏幕上的数字');
    Object.assign(code.input,{inputMode:'numeric',maxLength:6,enterKeyHint:'go'});
    const connect = () => {
        if (busy) return;
        if (!/^\d{6}$/.test(code.input.value.trim())) { code.setError('请输入 6 位数字配对码'); return; }
        ended = false;
        task(async () => {
            await pair(code.input.value.trim());
            await read();
            navigate('home');
            return '已连接电视';
        },'正在配对…','配对失败，请确认电视打开了配对页并重试。');
    };
    code.input.onkeydown = e => { if (e.key==='Enter' && !e.isComposing) connect(); };
    content.replaceChildren(
        title('连接电视'),
        list(code.label, row('立即配对',null,connect,null,'tint center')),
        foot('在电视上打开「手机管理」或任意需要手机配置的选项，扫码或输入屏幕上的 6 位配对码。新配对会替换原手机。'),
        desktopTipCard()
    );
}
async function api(action,data={},key=auth) {
    const response = await fetch('/api',{method:'POST',cache:'no-store',
        headers:{'Content-Type':'application/json','X-OTV':key},
        body:JSON.stringify({action,...data})});
    if (response.status===403 && action==='pair') {
        end();
        $('#model').textContent='配对码无效或已过期，请重新打开电视配对页';
    } else if (response.status===403 && key===auth) end();
    if (!response.ok) throw Error('request');
    return response.json();
}
async function task(fn,message='正在保存…',error='操作未完成，请检查电视连接并刷新。') {
    if (busy || ended) return;
    busy = true;
    document.body.classList.add('busy');
    if (message) toast(message,true);
    try {
        const success = await fn();
        toast(success || '');
    } catch (e) {
        if (e instanceof TypeError && !auth) end();
        if (e instanceof TypeError && !ended) {
            $('#model').textContent = '连接中断，请检查电视或重新扫码';
            toast('请确认电视上的 OTV 正在前台运行。');
        } else toast(ended ? '' : error);
    } finally {
        busy = false;
        document.body.classList.remove('busy');
    }
}
async function read() {
    state = await api('state');
    $('#model').textContent = state.device + ' · 已连接';
    $('nav').hidden = $('#session').hidden = false;
}
function save(action,data,after,progress) {
    return task(async () => {
        await api(action,data);
        dismiss();
        try { await read(); } catch {
            if (!ended) $('#model').textContent = '已保存，等待刷新';
            return ended ? '' : '已保存，请点击右上角「连接」刷新。';
        }
        render();
        if (after) after();
        return '已同步到电视';
    },progress);
}
/**
 * 轻量串行静默同步：用于行内一键开关/收藏/隐藏/上下移动，不锁全屏，防止连续点击冲突。
 */
function quickSave(action, data, okText='', onError) {
    if (ended) return Promise.resolve();
    writeChain = writeChain.then(async () => {
        if (ended) return;
        try {
            await api(action, data);
            await read();
            render();
            if (okText) toast(okText);
        } catch (e) {
            if (onError) onError();
            if (e instanceof TypeError && !ended) {
                $('#model').textContent = '连接中断，请检查电视';
                toast('操作失败，请确认 OTV 正在前台运行');
            } else if (!ended) {
                toast('同步失败，请稍后重试');
            }
        }
    });
    return writeChain;
}
async function saveChannel(button, data, confirmation) {
    const icon = button.textContent;
    button.disabled = true;
    button.setAttribute('aria-busy','true');
    button.replaceChildren(otvLoading());
    try {
        await quickSave('channel',data,confirmation);
    } finally {
        button.textContent = icon;
        button.disabled = false;
        button.removeAttribute('aria-busy');
    }
}
function clearBatch() {
    picking = false;
    pickedIds.clear();
    batchBar.hidden = true;
    batchBar.replaceChildren();
    document.body.classList.remove('has-batch');
}
function navigate(key) {
    if (key !== tab) clearBatch();
    tab = key;
    dismiss();
    render();
    window.scrollTo(0,0);
}
function render() {
    $('#title').textContent = tabs[tab];
    clearTimeout(homeTimer);
    const editing = tab==='manage' || tab==='groups';
    const parent = tab==='proxy' ? 'feeds' : editing ? 'channels' : tab;
    const editBtn = $('#edit');
    editBtn.hidden = parent !== 'channels';
    editBtn.textContent = editing ? '完成' : '管理';
    editBtn.classList.toggle('active', editing);
    editBtn.onclick = () => navigate(editing ? 'channels' : 'manage');
    $('#session').hidden = false;
    for (const b of $('nav').children) b.setAttribute('aria-selected',String(b.dataset.tab===parent));
    if (tab !== 'manage') clearBatch();
    content.replaceChildren();
    if (tab === 'youtube') youtubePage();
    else if (tab === 'home') home();
    else if (tab === 'guide') programGuide();
    else if (tab === 'settings') settingsPage();
    else if (parent === 'channels') {
        if (editing) content.append(segments({manage:'频道排序与管理',groups:'分组管理'},tab,navigate));
        if (tab==='groups') groups(); else channels(editing);
    } else {
        content.append(segments({feeds:'IPTV 直播源',proxy:'Clash 代理'},tab,navigate));
        feeds(tab==='proxy');
    }
}
for (const button of $('nav').children) button.onclick = () => navigate(button.dataset.tab);
$('#session').onclick = () => {
    show('连接管理',null,null,
        list(
            row(state.device,'当前局域网地址：' + location.origin),
            row('从电视刷新数据',null,() => task(async () => { await read(); dismiss(); render(); return '已刷新'; },'正在刷新…'),null,'tint'),
            row('断开连接',null,() => task(async () => { await api('disconnect'); end(); },'正在断开…'),null,'danger')
        ),
        foot('电视会记住这台手机。断开连接后需要重新扫码或输入配对码。仅限可信内网使用。'),
        title('浏览器访问与桌面快捷方式'),
        list(
            row('直接访问','手机浏览器输入 ' + location.origin + ' 即可打开'),
            row('iPhone · Safari','轻点底部「分享」→「添加到主屏幕」'),
            row('Android · Chrome / 系统浏览器','轻点右上角菜单 →「添加到主屏幕」或「创建桌面快捷方式」')
        ),
        foot('说明：局域网 HTTP 网页不支持安装为原生应用，只能添加桌面快捷方式。若电视 IP 改变请重新访问新地址。')
    );
};

function routeName(value) {
    if (!value) return '跟随上级';
    return policies[value] || state.nodes.find(n => n.value===value)?.name || '节点已不可用';
}
function routes(target,current,backFn) {
    const options = target.youtube ? {proxy:"Mihomo 自动选节点"} : {...policies};
    if (target.id) options[''] = '跟随上级';
    const pick = value => save(target.channel ? 'channel' : 'route',{...target,route:value});
    const search = el('input','search');
    search.type = 'search';
    search.placeholder = '搜索节点名称';
    const nodes = list();
    function choice(key,name,sub) {
        return row(name,sub,() => pick(key),key===(current||'') ? '✓' : '',key===(current||'')?'tint':'');
    }
    function fill() {
        const q = search.value.trim().toLowerCase();
        const items = state.nodes.filter(n => n.name.toLowerCase().includes(q));
        nodes.replaceChildren(...items.map(n => choice(n.value,n.name,n.ms?'首帧 '+n.ms+' ms':'')));
        if (!items.length) nodes.append(row('没有匹配的节点'));
    }
    search.oninput = fill;
    fill();
    const parts = [
        list(...Object.entries(options).map(([k,v])=>choice(k,v))),
        foot(target.youtube ? '开启代理时，视频解析、播放、封面、字幕和搜索都走 Mihomo。关闭代理后，YouTube 自动改为直连。' : '自动选择会优先直连，失败时自动尝试可用节点；仅代理或指定节点不会回退直连。'),
        ...(state.nodes.length ? [title('指定节点（共 ' + state.nodes.length + ' 个）'),search,nodes] : [foot('添加 Clash 订阅后即可选择指定节点。')])
    ];
    if (backFn) subShow(backFn,'播放线路',null,null,...parts);
    else show('播放线路',null,null,...parts);
}

function feeds(proxy) {
    const sources = state.feeds.filter(f => f.proxy===proxy);
    const active = sources.find(f => f.active);
    if (proxy) {
        // Clash 代理顶部总控卡片
        const hero = el('div','proxy-hero');
        const top = el('div','proxy-hero-top');
        const info = el('div');
        info.append(
            el('div','proxy-hero-title', state.tubeProxy ? (active ? '代理已开启' : '代理已开启，缺少订阅') : '代理未开启'),
            el('div','proxy-hero-sub', active ? '当前订阅：' + active.name + '（' + active.count + ' 个节点）' : '请先在下方添加 Clash 订阅')
        );
        const sw = el('input','switch');
        sw.type = 'checkbox';
        sw.checked = !!state.tubeProxy;
        sw.disabled = !active && !sw.checked;
        sw.setAttribute('aria-label','启用代理');
        sw.onchange = () => {
            const next = sw.checked;
            quickSave('proxy',{id:active ? active.id : '',enabled:next}, next ? '已开启代理' : '已关闭代理', () => { sw.checked = !next; });
        };
        top.append(info, sw);
        hero.append(top);
        if (active) {
            const grid = el('div','proxy-hero-grid');
            const routeBtn = el('button','proxy-stat');
            routeBtn.type = 'button';
            routeBtn.append(el('small','','默认播放线路'), el('strong','',routeName(state.route)));
            routeBtn.onclick = () => routes({}, state.route);
            const testBtn = el('button','proxy-stat');
            testBtn.type = 'button';
            testBtn.append(el('small','','节点延时测试'), el('strong','',state.nodes.length ? '测速 · ' + state.nodes.length + ' 个节点' : '暂无节点'));
            testBtn.disabled = !state.nodes.length;
            testBtn.onclick = () => probes.nodes(active);
            grid.append(routeBtn, testBtn);
            hero.append(grid);
        }
        content.append(hero, foot('仅作用于 OTV 内部网络请求，不影响电视上的其他应用。'));
    }

    const enabled = sources.filter(f => f.enabled);
    const addRow = row(proxy ? '添加 Clash 订阅' : '添加 IPTV 订阅',
        proxy ? '粘贴 Clash YAML 或 Base64 节点链接' : '粘贴 M3U / M3U8 链接，三步完成导入',
        () => form(proxy), null, 'tint');
    addRow.prepend(el('span','plus','+'));
    const topActions = [addRow];
    if (enabled.length && !proxy) {
        topActions.push(row('批量检测直播源','对比响应速度并抽查可用频道', () => task(async () => {
            await read();
            render();
            const latest = state.feeds.filter(f => !f.proxy && f.enabled);
            if (!latest.length) return '没有已启用的订阅';
            probes.menu(latest);
        },'正在读取最新频道列表…'), enabled.length + ' 个', 'tint'));
    }
    if (!proxy && sources.some(f => f.enabled && !f.updated)) {
        topActions.push(row('刷新同步状态','电视正在后台读取新订阅，点击查看最新状态',
            () => task(async () => { await read(); render(); return '状态已刷新'; },'正在刷新…'), null, 'tint'));
    }
    content.append(list(...topActions));

    content.append(title(proxy ? 'Clash 订阅列表' : 'IPTV 订阅列表'));
    if (!sources.length) {
        content.append(list(row(proxy ? '还没有 Clash 订阅' : '还没有 IPTV 订阅',
            proxy ? '如需通过代理观看受限直播源，请点击上方添加。' : '点击上方「添加 IPTV 订阅」，粘贴链接即可导入频道。')));
        return;
    }

    const stack = el('div','feed-stack');
    for (const f of sources) {
        const card = el('div','feed-card' + (!f.enabled && !proxy ? ' is-disabled' : '') + (proxy && f.active ? ' is-active' : ''));
        const head = el('div','feed-head');
        const badge = el('span','badge ' + (!f.enabled && !proxy ? 'dim' : proxy ? 'proxy' : 'play'), proxy ? 'M' : 'TV');
        const info = el('div','feed-info');
        const nameRow = el('div','feed-name', f.name);
        if (proxy && f.active) nameRow.append(el('span','tag live','当前生效'));
        if (!proxy && f.route) nameRow.append(el('span','tag',routeName(f.route)));
        const countText = f.count + (proxy ? ' 个节点' : ' 个频道');
        const statusText = !f.updated ? (f.failed ? '首次同步失败，请点更新重试' : '尚未同步')
            : f.failed ? '上次更新失败，保留旧内容' : '更新于 ' + timeText(f.updated, true);
        const meta = el('div','feed-meta' + (f.failed ? ' warning' : ''), countText + ' · ' + statusText);
        info.append(nameRow, meta);
        const report = probes.summary(f);
        if (report) info.append(el('div','feed-probe',report));
        head.append(badge, info);

        if (!proxy) {
            const sw = el('input','switch');
            sw.type = 'checkbox';
            sw.checked = !!f.enabled;
            sw.setAttribute('aria-label','启用 ' + f.name);
            sw.onchange = () => {
                const next = sw.checked;
                quickSave('enabled',{id:f.id,enabled:next}, next ? '已启用 ' + f.name : '已停用 ' + f.name, () => { sw.checked = !next; });
            };
            head.append(sw);
        }
        card.append(head);

        const btns = el('div','feed-btns');
        if (proxy && !f.active) {
            const useBtn = el('button','feed-btn primary','设为当前');
            useBtn.type = 'button';
            useBtn.onclick = () => quickSave('proxy',{id:f.id,enabled:true},'已切换为 ' + f.name);
            btns.append(useBtn);
        }
        const updBtn = el('button','feed-btn tint','立即更新');
        updBtn.type = 'button';
        updBtn.onclick = () => save('update',{id:f.id},null,'电视正在更新…');
        const probeBtn = el('button','feed-btn','检测');
        probeBtn.type = 'button';
        probeBtn.onclick = () => probes.menu([f]);
        const moreBtn = el('button','feed-btn','更多设置');
        moreBtn.type = 'button';
        moreBtn.onclick = () => manage(f);
        btns.append(updBtn, probeBtn, moreBtn);
        card.append(btns);
        stack.append(card);
    }
    content.append(stack, foot(proxy
        ? '仅导入代理节点，不导入远程控制与系统代理设置。'
        : '订阅链接由电视直接拉取，手机端仅发送配置指令。'));
}

function manage(f) {
    const id = f.id;
    const reopen = () => {
        const latest = state.feeds.find(x => x.id === id);
        if (latest) manage(latest); else dismiss();
    };
    const rows = [];
    if (f.proxy) {
        if (!f.active) rows.push(row('设为当前代理订阅',null,()=>save('proxy',{id,enabled:true}),null,'tint'));
        else rows.push(row('当前生效订阅',f.count + ' 个节点'));
    } else {
        rows.push(toggle('启用此订阅',f.enabled,enabled=>save('enabled',{id,enabled})).label);
        rows.push(row('播放线路',null,()=>routes({id},f.route,reopen),routeName(f.route)));
        rows.push(row('节目表',f.custom?'自定义 XMLTV':f.guide?'自动识别':'未设置',()=>form(false,f,{},reopen)));
        if (f.enabled && f.guide) rows.push(row('仅更新节目表',null,()=>refreshGuide(f),null,'tint'));
    }
    rows.push(picker('自动更新频率',{0:'仅手动',6:'每 6 小时',12:'每 12 小时',24:'每天',48:'每两天'},f.hours,
        hours=>save('hours',{id,hours:Number(hours)})));
    show(f.name,null,null,
        list(...rows),
        foot('自动更新仅在电视打开 OTV 时触发。'),
        list(
            row('编辑订阅链接与名称',null,()=>form(f.proxy,f,{},reopen)),
            row(f.proxy?'检测订阅与节点':'可用性与延时检测',probes.summary(f)||null,()=>probes.menu([f]),null,'tint'),
            row('立即更新',null,()=>save('update',{id},null,'电视正在更新…'),null,'tint')
        ),
        list(row('删除此订阅',null,()=>subShow(reopen,'删除订阅','确认删除',()=>save('delete',{id}),
            list(row(f.name,'将从电视移除此订阅及其中的全部' + (f.proxy ? '节点' : '频道') + '。'))),null,'danger'))
    );
}

function refreshGuide(feed) {
    return task(async () => {
        await api('refreshGuide',{id:feed.id});
        dismiss();
        if (tab==='guide') programGuide();
        return '已更新 ' + feed.name + ' 的节目表';
    },'正在更新节目表…','更新失败，请检查节目表来源和频道 ID。');
}

function form(proxy,old=null,draft={},backFn=null) {
    const initUrl = draft.url ?? (!proxy ? (old?.url || '') : '');
    const initGuide = draft.guide ?? (!proxy ? (old?.guideUrl || '') : '');
    const link = field('订阅链接', initUrl, old && proxy ? '留空则保留原链接' : '粘贴 https:// 开头的订阅地址','url');
    const name = field('名称（可选）',draft.name??old?.name??'','留空自动使用域名');
    const xml = field('XMLTV 节目表链接', initGuide, '留空自动识别','url');
    const http = toggle('允许未加密的 HTTP 视频流',draft.http??old?.http);
    const reset = toggle('恢复自动识别节目表',draft.resetGuide);
    const mainList = list(link.label, name.label);
    const nodes = [mainList];
    if (!proxy) {
        const adv = el('details','advanced');
        if (old?.custom || old?.http || draft.guide || draft.http || draft.resetGuide) adv.open = true;
        adv.append(el('summary','','高级选项（节目表 / HTTP 视频）'));
        const advItems = [xml.label];
        if (old?.custom) advItems.push(reset.label);
        advItems.push(http.label);
        adv.append(list(...advItems));
        nodes.push(adv);
    }
    nodes.push(foot(old && proxy
        ? '为保护代理凭证，原有链接不会回传显示，留空即保留原地址。'
        : '订阅链接可能包含个人账号凭证，请只添加可信来源。'));

    const submit = () => {
        const data = {
            id: old?.id, proxy,
            name: name.input.value.trim(),
            url: link.input.value.trim(),
            guide: xml.input.value.trim(),
            http: http.input.checked,
            resetGuide: reset.input.checked
        };
        if (!data.url && !old) { link.setError('请粘贴订阅链接'); return; }
        if (data.url && !/^https:\/\//i.test(data.url)) { link.setError('仅支持 https:// 开头的链接'); return; }
        if (data.guide && !/^https:\/\//i.test(data.guide)) { xml.setError('节目表链接需以 https:// 开头'); return; }
        task(async () => {
            const preview = await api('preview',data);
            const rows = [row(preview.name,null,null,preview.count + (proxy ? ' 个节点' : ' 个频道'))];
            if (!proxy) rows.push(
                row('已跳过无效项',null,null,String(preview.skipped)),
                row('节目表',null,null,preview.guide ? '已检测到' : '未设置')
            );
            subShow(() => form(proxy,old,data,backFn), '确认导入', '保存',
                () => save('confirm',{receipt:preview.receipt}),
                list(...rows),
                ...(proxy ? [foot('首次添加将自动启用代理线路。')] : [])
            );
        },'电视正在读取订阅…','无法读取订阅，请检查链接、网络线路与订阅格式。');
    };
    const titleText = (old ? '编辑' : '添加') + (proxy ? ' Clash' : ' IPTV') + ' 订阅';
    if (backFn) subShow(backFn, titleText, '预览', submit, ...nodes);
    else show(titleText, '预览', submit, ...nodes);
}

function position(index,count) {
    const fieldRow = field('排列位置（1 – ' + count + '）',String(index+1),'','number');
    Object.assign(fieldRow.input,{min:1,max:count,step:1,required:true});
    return fieldRow;
}

function groups() {
    if (!state.groups.length) {
        content.append(list(row('暂无分组','添加带有分组信息的 IPTV 订阅后即可在此管理。',()=>navigate('feeds'))));
        return;
    }
    const counts = new Map();
    for (const c of state.channels) counts.set(c.group,(counts.get(c.group)||0)+1);
    const box = el('div','ch-list');
    state.groups.forEach((g,index) => {
        const line = el('div','ch-row' + (g.hidden ? ' is-hidden' : ''));
        const main = el('button','ch-main');
        main.type = 'button';
        const displayName = g.alias || g.name;
        main.append(el('span','ch-title',displayName));
        const tags = el('span','ch-tags');
        tags.append(el('span','tag',(counts.get(g.name)||0) + ' 个频道'));
        if (g.alias) tags.append(el('span','','原名：' + g.name));
        if (g.hidden) tags.append(el('span','tag warn','已隐藏'));
        main.append(tags);
        main.onclick = () => {
            const alias = field('分组显示名称',g.alias||'',g.name);
            const order = position(index,state.groups.length);
            const visible = toggle('在电视分组菜单中显示',!g.hidden);
            show(displayName,'保存',()=>{
                if (!order.input.reportValidity()) return;
                save('group',{name:g.name,index:Number(order.input.value)-1,alias:alias.input.value.trim(),
                    hidden:!visible.input.checked});
            },list(alias.label,order.label,visible.label),foot('名称留空恢复原名。隐藏分组仅在分组菜单中隐藏，不会删除频道。'));
        };

        const ops = el('div','ch-ops');
        const visBtn = el('button','icon-btn' + (g.hidden ? ' hide-on' : ''), g.hidden ? '⊘' : '◉');
        visBtn.type = 'button';
        visBtn.title = g.hidden ? '显示分组' : '隐藏分组';
        visBtn.setAttribute('aria-label', visBtn.title);
        visBtn.onclick = () => quickSave('group',{name:g.name,index,alias:g.alias||'',hidden:!g.hidden},
            g.hidden ? '已显示分组' : '已隐藏分组');

        const upBtn = el('button','icon-btn','↑');
        upBtn.type = 'button';
        upBtn.disabled = index === 0;
        upBtn.setAttribute('aria-label','上移分组');
        upBtn.onclick = () => quickSave('group',{name:g.name,index:index-1,alias:g.alias||'',hidden:!!g.hidden});

        const downBtn = el('button','icon-btn','↓');
        downBtn.type = 'button';
        downBtn.disabled = index === state.groups.length - 1;
        downBtn.setAttribute('aria-label','下移分组');
        downBtn.onclick = () => quickSave('group',{name:g.name,index:index+1,alias:g.alias||'',hidden:!!g.hidden});

        ops.append(visBtn, upBtn, downBtn);
        line.append(el('span','ch-idx',String(index+1)), main, ops);
        box.append(line);
    });
    content.append(box, foot('点按分组名称可重命名或指定位置；右侧按钮可一键显隐和上下微调。'));
}

function channelSettings(c,index) {
    const reopen = () => {
        const idx = state.channels.findIndex(x => x.id === c.id);
        if (idx >= 0) channelSettings(state.channels[idx], idx); else dismiss();
    };
    const fav = toggle('我的收藏',c.favorite);
    const visible = toggle('在电视显示',!c.hidden);
    const order = position(index,state.channels.length);
    const name = field('频道名称',c.name===c.original?'':c.name,c.original);
    const xml = field('节目表 ID',c.xml||'',c.tvg||'自动匹配');
    const quickMoves = [];
    if (index > 0) quickMoves.push(row('移至最顶部',null,()=>save('channel',{id:c.id,index:0}),null,'tint'));
    if (index < state.channels.length - 1) quickMoves.push(row('移至最末尾',null,()=>save('channel',{id:c.id,index:state.channels.length-1}),null,'tint'));

    const controls = [
        list(name.label, fav.label, visible.label, order.label, xml.label),
        list(
            ...(c.hidden ? [] : [row('在电视播放',null,()=>remote('select',c.id),null,'tint')]),
            row('频道台标',null,()=>logoForm(c, reopen),c.art?'自定义':'默认'),
            ...quickMoves
        )
    ];
    if (c.merged) controls.push(list(row('拆分备用播放源',c.streams + ' 个播放地址',
        ()=>save('batch',{ids:[c.id],operation:'split'}),null,'tint')));
    if (!c.youtube && c.feed !== '0') controls.push(list(
        row(c.streams > 1 ? '比较全部播放源' : '检测播放源','按电视首选线路读取媒体数据',()=>probes.selected([c]),null,'tint'),
        row('播放线路',null,()=>routes({id:c.id,channel:true},c.route,reopen),routeName(c.route))
    ));
    show(c.name,'保存',()=>{
        if (!order.input.reportValidity()) return;
        const to = Number(order.input.value)-1;
        save('channel',{
            id:c.id, name:name.input.value.trim(), xml_id:xml.input.value.trim(),
            favorite:fav.input.checked===c.favorite ? undefined : fav.input.checked,
            hidden:!visible.input.checked===c.hidden ? undefined : !visible.input.checked,
            index:to===index ? undefined : to
        });
    },...controls,foot('名称留空恢复原名。节目表 ID 在下次更新节目表时生效。'));
}

function updatePlayingTiles() {
    for (const tile of content.querySelectorAll('.agrid .atile')) {
        const c = state.channels[tile.dataset.index];
        if (!c) continue;
        const current = c.id === state.current;
        if (tile.classList.contains('now') !== current) {
            tile.classList.toggle('now',current);
            tile.querySelector('.corner').textContent = current ? '正在播放' : c.youtube ? 'YouTube' : c.feed==='0' ? 'DTMB' : 'IPTV';
        }
    }
}

function renderBatchBar(visibleIds) {
    if (!picking || tab !== 'manage') {
        batchBar.hidden = true;
        document.body.classList.remove('has-batch');
        return;
    }
    const targets = state.channels.filter(c => pickedIds.has(c.id));
    const count = targets.length;
    const run = (operation,value='') => save('batch',{ids:Array.from(pickedIds),operation,value}, () => clearBatch());
    batchBar.hidden = false;
    document.body.classList.add('has-batch');
    const btns = [
        el('span','batch-count','已选 ' + count)
    ];
    const makeBtn = (label, fn, cls='', disabled=false) => {
        const b = el('button',cls,label);
        b.type = 'button';
        b.disabled = disabled;
        b.onclick = fn;
        return b;
    };
    btns.push(
        makeBtn('收藏', () => run('favorite'), '', !count),
        makeBtn('隐藏', () => run('hide'), '', !count),
        makeBtn('显示', () => run('show'), '', !count),
        makeBtn('更多操作…', () => {
            const rows = [
                row('添加收藏',null,()=>run('favorite')),
                row('取消收藏',null,()=>run('unfavorite')),
                row('在电视显示',null,()=>run('show')),
                row('隐藏所选频道',null,()=>run('hide'))
            ];
            if (targets.every(c => c.feed !== '0')) {
                rows.push(row('移动至分组',null,()=>{
                    const input = field('分组名称','','留空恢复原分组');
                    show('移动至分组','保存',()=>run('category',input.input.value),list(input.label));
                }));
                if (targets.length >= 2 && targets.length <= 12 && targets.every(c => !c.youtube && !c.merged && c.feed===targets[0].feed)) {
                    rows.push(row('合并为备用源',null,()=>show('合并频道','确认合并',()=>run('merge'),
                        foot('保留「' + targets[0].name + '」，其余选中频道作为它的备用播放源，可在频道详情中随时拆分。'))));
                }
                if (targets.every(c=>!c.youtube)) rows.push(row('检测播放源','逐个检测所选频道的首选源',()=>probes.selected(targets),null,'tint'));
            }
            show('批量操作（已选 ' + count + ' 个）',null,null,list(...rows),
                foot('同一订阅的 2–12 个独立频道可合并为备用源，保留排序最前的频道。'));
        }, 'primary', !count)
    );
    batchBar.replaceChildren(...btns);
}

function channels(editing) {
    if (!state.channels.length) {
        content.append(list(row('暂无频道','请先在「订阅」页添加 IPTV 订阅，或在电视上完成地面搜台。',()=>navigate('feeds'))));
        return;
    }
    const toolbar = el('div','toolbar');
    const search = el('input','search');
    search.type = 'search';
    search.value = query;
    search.enterKeyHint = 'search';
    search.setAttribute('autocorrect','off');
    search.placeholder = '搜索频道名、台号或分组';
    const filters = el('div','filters');
    toolbar.append(search, filters);

    const mgrBar = editing ? el('div','mgr-bar') : null;
    const container = el('div', editing ? 'ch-list' : 'agrid');
    const more = list();
    more.classList.add('more');
    const tip = foot(editing
        ? '右侧快捷按钮可直接收藏、显隐和微调顺序；点频道名称可改名、置顶、设台标或选线路。'
        : '点按频道直接在电视切换播放；点右上角「管理」可整理频道。');

    const options = [
        ['all','全部'],
        ['favorite','收藏'],
        ...(editing ? [['hidden','已隐藏']] : []),
        ['0','DTMB'],
        ...(state.channels.some(c=>c.youtube) ? [[state.channels.find(c=>c.youtube).feed,'YouTube']] : []),
        ...state.feeds.filter(f => !f.proxy && f.enabled).map(f => [f.id, f.name])
    ];
    if (!options.some(([key]) => key === filter)) filter = 'all';
    const aliases = new Map(state.groups.map(g => [g.name, g.alias || g.name]));

    function matchedList() {
        const q = query.toLowerCase().trim();
        const result = [];
        state.channels.forEach((c, index) => {
            if (!editing && c.hidden) return;
            if (filter !== 'all' && !(filter === 'favorite' ? c.favorite : filter === 'hidden' ? c.hidden : c.feed === filter)) return;
            if (q && !(c.name + ' ' + c.number + ' ' + (aliases.get(c.group) || '')).toLowerCase().includes(q)) return;
            result.push({c, index});
        });
        return result;
    }

    function fill() {
        filters.replaceChildren(...options.map(([key,name]) => {
            const b = el('button', key === filter ? 'selected' : '', name);
            b.type = 'button';
            b.onclick = () => { filter = key; limit = 80; fill(); };
            return b;
        }));
        const matched = matchedList();
        const visibleSlice = matched.slice(0, limit);

        if (editing) {
            const hiddenCount = state.channels.filter(c => c.hidden).length;
            const meta = el('span','mgr-meta','共 ' + matched.length + ' 个' + (hiddenCount ? ' · 已隐藏 ' + hiddenCount : ''));
            const btns = el('div','mgr-btns');
            if (picking) {
                const allBtn = el('button','link','全选当前');
                allBtn.type = 'button';
                allBtn.onclick = () => {
                    for (const {c} of matched.slice(0, 250)) pickedIds.add(c.id);
                    if (matched.length > 250) toast('单次最多选择 250 个频道');
                    fill();
                };
                const cancelPick = el('button','link','退出多选');
                cancelPick.type = 'button';
                cancelPick.onclick = () => { clearBatch(); fill(); };
                btns.append(allBtn, cancelPick);
            } else {
                const pickBtn = el('button','link','多选批量');
                pickBtn.type = 'button';
                pickBtn.onclick = () => { picking = true; pickedIds.clear(); fill(); };
                btns.append(pickBtn);
            }
            mgrBar.replaceChildren(meta, btns);

            const rows = visibleSlice.map(({c, index}) => {
                const current = c.id === state.current;
                const selected = picking && pickedIds.has(c.id);
                const line = el('div','ch-row' + (c.hidden ? ' is-hidden' : '') + (current ? ' is-now' : '') + (selected ? ' is-picked' : ''));
                if (picking) {
                    const check = el('button','ch-check', selected ? '✓' : '');
                    check.type = 'button';
                    check.setAttribute('aria-label','选择 ' + c.name);
                    line.append(check);
                } else {
                    line.append(el('span','ch-idx',String(index+1)));
                }
                const main = el('button','ch-main');
                main.type = 'button';
                main.append(el('span','ch-title',c.name));
                const tags = el('span','ch-tags');
                if (current) tags.append(el('span','tag live','正在播放'));
                if (c.hidden) tags.append(el('span','tag warn','已隐藏'));
                tags.append(el('span','tag',c.feed === '0' ? 'DTMB' : (aliases.get(c.group) || 'IPTV')));
                if (c.streams > 1) tags.append(el('span','tag',c.streams + ' 源'));
                main.append(tags);
                line.append(main);

                if (picking) {
                    const togglePick = () => {
                        if (pickedIds.has(c.id)) pickedIds.delete(c.id);
                        else if (pickedIds.size < 250) pickedIds.add(c.id);
                        else toast('每次最多选择 250 个频道');
                        fill();
                    };
                    line.onclick = togglePick;
                } else {
                    main.onclick = () => channelSettings(c, index);
                    const ops = el('div','ch-ops');
                    const favBtn = el('button','icon-btn' + (c.favorite ? ' fav-on' : ''), c.favorite ? '★' : '☆');
                    favBtn.type = 'button';
                    favBtn.setAttribute('aria-label', c.favorite ? '取消收藏' : '收藏');
                    favBtn.onclick = () => {
                        saveChannel(favBtn,{id:c.id,favorite:!c.favorite}, c.favorite ? '已取消收藏' : '已收藏');
                    };

                    const visBtn = el('button','icon-btn' + (c.hidden ? ' hide-on' : ''), c.hidden ? '⊘' : '◉');
                    visBtn.type = 'button';
                    visBtn.setAttribute('aria-label', c.hidden ? '恢复显示' : '隐藏频道');
                    visBtn.onclick = () => {
                        saveChannel(visBtn,{id:c.id,hidden:!c.hidden}, c.hidden ? '已恢复显示' : '已隐藏');
                    };

                    const upBtn = el('button','icon-btn','↑');
                    upBtn.type = 'button';
                    upBtn.disabled = index === 0;
                    upBtn.setAttribute('aria-label','上移一位');
                    upBtn.onclick = () => {
                        saveChannel(upBtn,{id:c.id,index:index-1});
                    };

                    const downBtn = el('button','icon-btn','↓');
                    downBtn.type = 'button';
                    downBtn.disabled = index === state.channels.length - 1;
                    downBtn.setAttribute('aria-label','下移一位');
                    downBtn.onclick = () => {
                        saveChannel(downBtn,{id:c.id,index:index+1});
                    };

                    ops.append(favBtn, visBtn, upBtn, downBtn);
                    line.append(ops);
                }
                return line;
            });
            container.replaceChildren(...(rows.length ? rows : [row('没有匹配的频道')]));
            renderBatchBar(matched.map(x => x.c.id));
        } else {
            const tiles = visibleSlice.map(({c, index}) => {
                const current = c.id === state.current;
                const tile = el('button','atile' + (current ? ' now' : ''));
                tile.type = 'button';
                tile.dataset.index = String(index);
                const face = el('span','tpic',c.number || c.name.slice(0,3));
                face.append(el('span','corner',current ? '正在播放' : c.youtube ? 'YouTube' : c.feed==='0' ? 'DTMB' : 'IPTV'));
                if (c.favorite) face.append(el('span','star','★'));
                append(tile, face, el('span','n',c.name));
                tile.onclick = () => remote('select', c.id, c.name);
                return tile;
            });
            container.replaceChildren(...(tiles.length ? tiles : [foot('没有匹配的频道')]));
        }

        more.hidden = matched.length <= limit;
        if (!more.hidden) {
            const remain = matched.length - limit;
            more.replaceChildren(row('继续加载 ' + Math.min(80, remain) + ' 个频道（剩余 ' + remain + ' 个）',
                null, () => { limit += 80; fill(); }, null, 'tint center'));
        }
    }

    search.oninput = () => { query = search.value; limit = 80; fill(); };
    fill();
    content.append(toolbar);
    if (mgrBar) content.append(mgrBar);
    content.append(container, more, tip);
}

task(async () => {
    if (ticket) {
        await pair(ticket);
    } else {
        try { auth = localStorage.getItem('otv'); } catch {}
    }
    if (!auth) { end(); return; }
    await read();
    if (initial?.startsWith('edit-')) {
        const feed = state.feeds.find(f => f.id === initial.slice(5));
        navigate(feed?.proxy ? 'proxy' : 'feeds');
        if (feed) form(feed.proxy, feed);
    } else if (initial === 'guide-sources') {
        navigate('guide');
        sourceList();
    } else {
        navigate(initial === 'clash' ? 'proxy' : Object.prototype.hasOwnProperty.call(tabs, initial) ? initial : 'home');
        if (initial === 'clash' || initial === 'add') form(initial === 'clash');
    }
},'','暂时无法读取设置，请保持电视打开 OTV 并刷新页面。').finally(() => {
    if ($('#model .otv-loading')) $('#model').textContent = '尚未连接电视';
});
