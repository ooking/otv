'use strict';

// Subscription links and proxy credentials are never part of the state snapshot.
const $ = selector => document.querySelector(selector);
const content = $('#content'), sheet = $('#sheet'), body = $('#sheet-body');
const tabs = {home:'首页', channels:'频道', manage:'编辑频道', groups:'分组', guide:'节目表', feeds:'订阅', proxy:'订阅', settings:'设置'};
const policies = {auto:'自动选择', direct:'仅直连', proxy:'仅代理'};
const [ticket, initial] = location.hash.slice(1).split('/');
history.replaceState(null, '', '/');
let auth = '', state, tab = 'home', busy = false, ended = false;
let filter = 'all', query = '', limit = 60, toastTimer, lastFocus;

function el(tag, cls, text) {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text !== undefined) node.textContent = text;
    return node;
}
function append(parent, ...children) { parent.append(...children); return parent; }
function list(...children) { return append(el('div','list'),...children); }
function title(text) { return el('h2','',text); }
function foot(text) { return el('p','foot',text); }
function row(text, sub, fn, value, cls='') {
    const line = el(fn ? 'button' : 'div', 'item ' + cls);
    const label = el('span','txt',text);
    if (sub) label.append(el('span','sub',sub));
    line.append(label);
    if (value) line.append(el('span','val',value));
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
    const label = el('label', type==='url' ? 'item field' : 'item');
    append(label,el('span','',text),input);
    return {label,input};
}
function toggle(text,value,fn) {
    const input = el('input','switch');
    input.type = 'checkbox';
    input.checked = !!value;
    if (fn) input.onchange = () => {
        const next = input.checked;
        input.checked = !next;
        fn(next);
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
function toast(text,sticky=false) {
    clearTimeout(toastTimer);
    const box = $('.toast');
    box.textContent = text;
    box.classList.toggle('on',!!text);
    if (!sticky) toastTimer = setTimeout(() => box.classList.remove('on'),3500);
}
function show(text,button,fn,...children) {
    probes.stop();
    if (sheet.hidden) lastFocus = document.activeElement;
    $('#sheet-title').textContent = text;
    $('#done').textContent = button || '完成';
    $('#done').onclick = fn || dismiss;
    $('#cancel').textContent = fn ? '取消' : '';
    $('#cancel').disabled = !fn;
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
$('#cancel').onclick = $('.scrim').onclick = () => { if (!busy) dismiss(); };
document.addEventListener('keydown',e => { if (e.key==='Escape' && !busy) dismiss(); });

async function pair(key) {
    const grant = await api('pair',{},key);
    auth = grant.session;
    try { localStorage.setItem('otv',auth); } catch {}
}
function end() {
    ended = true;
    probes.clear();
    clearTimeout(homeTimer);
    state = null;
    try { if (localStorage.getItem('otv')===auth) localStorage.removeItem('otv'); } catch {}
    auth = '';
    dismiss();
    $('#edit').hidden = true;
    $('nav').hidden = $('#session').hidden = true;
    $('#title').textContent = 'OTV';
    $('#model').textContent = '连接已断开';
    const code=field('配对码','','6 位数字');
    Object.assign(code.input,{inputMode:'numeric',maxLength:6});
    const connect=()=>{
        if (busy) return;
        if (!/^\d{6}$/.test(code.input.value)) { toast('请输入 6 位配对码'); return; }
        ended=false;
        task(async()=>{
            await pair(code.input.value);
            await read();
            navigate('home');
        },'正在配对…','连接失败，请刷新页面重试。');
    };
    code.input.onkeydown=e=>{ if (e.key==='Enter') connect(); };
    content.replaceChildren(title('连接电视'),list(code.label,row('配对',null,connect,null,'tint center')),
        foot('在电视上打开「手机设置」，如已配对请选择「重新扫码」。输入屏幕上的配对码，或直接扫码。新配对会替换原设备。'),
        foot('仅在可信内网使用，HTTP 明文传输。'));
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
    toast(message,true);
    try {
        const success = await fn();
        toast(success || '');
    } catch (e) {
        if (e instanceof TypeError && !auth) end();
        if (e instanceof TypeError && !ended) {
            $('#model').textContent = '连接中断，请检查电视或重新扫码';
            toast('请确认 OTV 正在运行。重新扫码可建立新连接。');
        } else toast(ended ? '' : error);
    } finally {
        busy = false;
        document.body.classList.remove('busy');
    }
}
async function read() {
    state = await api('state');
    $('#model').textContent = 'OTV · ' + state.device;
    $('nav').hidden = $('#session').hidden = false;
}
function save(action,data,after,progress) {
    return task(async () => {
        await api(action,data);
        dismiss();
        try { await read(); } catch {
            if (!ended) $('#model').textContent = '已保存，等待刷新';
            return ended ? '' : '已保存，请从连接管理刷新。';
        }
        render();
        if (after) after();
        return '已同步到电视';
    },progress);
}
function navigate(key) {
    tab = key;
    dismiss();
    render();
    window.scrollTo(0,0);
}
function render() {
    $('#title').textContent = tabs[tab];
    clearTimeout(homeTimer);
    const editing = tab==='manage' || tab==='groups';
    const parent = tab==='proxy'?'feeds':editing?'channels':tab;
    $('#edit').hidden = parent!=='channels';
    $('#edit').textContent = editing?'完成':'编辑';
    $('#edit').onclick = ()=>navigate(editing?'channels':'manage');
    $('#session').hidden = parent==='channels';
    for (const b of $('nav').children) b.setAttribute('aria-selected',String(b.dataset.tab===parent));
    content.replaceChildren();
    if (tab === 'home') home();
    else if (tab === 'guide') programGuide();
    else if (tab === 'settings') settingsPage();
    else if (parent === 'channels') {
        if (editing) content.append(segments({manage:'全部频道',groups:'分组管理'},tab,navigate));
        if (tab==='groups') groups(); else channels(editing);
    } else {
        content.append(segments({feeds:'IPTV 直播源',proxy:'Clash 代理'},tab,navigate));
        feeds(tab==='proxy');
    }
}
for (const button of $('nav').children) button.onclick = () => navigate(button.dataset.tab);
$('#session').onclick = () => {
    const license = el('a','item tint','Aerial TV · MIT License');
    license.href = '/aerial-license.txt';
    license.target = '_blank';
    license.rel = 'noopener';
    show('连接管理',null,null,list(row(state.device,'此手机已连接 OTV'),
        row('从电视刷新',null,() => task(async () => { await read(); dismiss(); render(); },'正在刷新…'),null,'tint'),
        row('断开连接',null,() => task(async () => { await api('disconnect'); end(); },'正在断开…'),null,'danger')),
        foot('电视会记住这台手机。断开连接后需要重新配对。HTTP 明文传输，仅限可信内网。'),
        title('添加到主屏幕'),list(row('iPhone · Safari','轻点分享，选择「添加到主屏幕」。'),
        row('Android · Chrome','打开右上角菜单，选择「添加到主屏幕」或「创建快捷方式」。')),
        foot('下次打开 OTV 后可从桌面访问。若电视 IP 地址改变，请重新扫码。'),title('界面参考'),list(license));
};

function routeName(value) {
    if (!value) return '跟随上级';
    return policies[value] || state.nodes.find(n => n.value===value)?.name || '节点已不可用';
}
function routes(target,current) {
    const options = {...policies};
    if (target.id) options[''] = '跟随上级';
    const pick = value => save(target.channel ? 'channel' : 'route',{...target,route:value});
    const search = el('input','search');
    search.placeholder = '搜索节点';
    const nodes = list();
    function choice(key,name,sub) {
        return row(name,sub,() => pick(key),key===(current||'') ? '✓' : '',key===(current||'')?'tint':'');
    }
    function fill() {
        const items = state.nodes.filter(n => n.name.toLowerCase().includes(search.value.trim().toLowerCase()));
        nodes.replaceChildren(...items.map(n => choice(n.value,n.name,n.ms?'首帧 '+n.ms+' 毫秒':'')));
        if (!items.length) nodes.append(row('没有匹配的节点'));
    }
    search.oninput = fill;
    fill();
    show('播放线路',null,null,list(...Object.entries(options).map(([k,v])=>choice(k,v))),
        foot('自动选择会尝试直连和可用节点。仅代理或指定节点不会回退直连。'),
        ...(state.nodes.length ? [title('指定节点'),search,nodes] : [foot('添加 Clash 订阅后即可指定节点。')]));
}
function feeds(proxy) {
    const sources = state.feeds.filter(f => f.proxy===proxy);
    const active = sources.find(f => f.active);
    if (proxy && active) {
        const control = toggle('启用代理',state.enabled,enabled => save('proxy',{id:active.id,enabled}));
        const controls=list(control.label,row('默认播放线路',active.name,()=>routes({},state.route),routeName(state.route)));
        if (state.nodes.length) controls.append(row('节点延时测试','单测或批量测试，按延时排序',()=>probes.nodes(active),state.nodes.length+' 个','tint'));
        content.append(controls,
            foot('只用于 OTV 的网络请求，不改变电视上其他应用的网络。'));
    }
    const enabled=sources.filter(f=>f.enabled);
    if (enabled.length) content.append(list(row(proxy?'检测 Clash 订阅':'检测直播源',
        proxy?'检查订阅地址和节点配置':'比较订阅延时，抽查各订阅的频道',
        ()=>task(async()=>{
            // A newly installed TV may still be loading the preset subscriptions.
            await read();
            render();
            const latest=state.feeds.filter(f=>f.proxy===proxy && f.enabled);
            if (!latest.length) return '没有已启用的订阅';
            probes.menu(latest);
        },'正在读取最新频道列表…'),enabled.length+' 个','tint')));
    if (!proxy && sources.some(f=>f.enabled && !f.updated)) {
        content.append(list(row('刷新同步状态','电视会依次加载新订阅。同步失败时可配置代理后再单独更新。',
            ()=>task(async()=>{ await read(); render(); },'正在刷新…'),null,'tint')));
    }
    const add = row(proxy?'添加 Clash 订阅':'添加 IPTV 订阅',null,()=>form(proxy),null,'tint');
    add.prepend(el('span','plus','+'));
    content.append(title(proxy?'Clash 订阅':'IPTV 订阅'),list(...sources.map(f => {
        const count = f.count+(proxy?' 个节点':' 个频道');
        const status = !f.updated ? (f.failed?'首次同步失败，可手动更新':'尚未同步')
            : f.failed?'更新失败，保留上次内容':new Date(f.updated).toLocaleString('zh-CN');
        const line = row(f.name,count+' · '+status,()=>manage(f),
            proxy ? (f.active?'当前':'') : (f.enabled?'':'已停用'));
        line.prepend(el('span','badge '+(!f.enabled?'dim':proxy?'proxy':'play'),proxy?'M':'TV'));
        if (f.failed) line.querySelector('.sub').classList.add('warning');
        const report=probes.summary(f);
        if (report) line.querySelector('.txt').append(el('span','sub probe-last',report));
        return line;
    }),add),foot(proxy?'支持含节点的 Clash YAML 和常见 Base64 节点订阅。只导入节点，不导入远程控制和系统代理设置。':
        '粘贴 M3U 或 M3U8 频道列表，预览后保存。订阅由电视获取，手机无需安装应用。'));
    if (!proxy) content.append(title('电视上的频道'),list(
        row('频道管理','收藏、隐藏或拖动排序',()=>navigate('manage'),String(state.channels.length)),
        row('分组管理','重命名和调整顺序',()=>navigate('groups'),String(state.groups.length))));
}
function manage(f) {
    const id = f.id, rows = [row(f.proxy?'检测订阅':'可用性与延时检测',probes.summary(f)||null,()=>probes.menu([f]),null,'tint')];
    if (f.proxy) {
        if (!f.active) rows.push(row('使用此订阅',null,()=>save('proxy',{id,enabled:true}),null,'tint'));
        else rows.push(row('当前代理订阅',f.count+' 个节点'));
    } else {
        rows.push(toggle('启用订阅',f.enabled,enabled=>save('enabled',{id,enabled})).label);
        rows.push(row('播放线路',null,()=>routes({id},f.route),routeName(f.route)));
        rows.push(row('节目表',f.custom?'自定义 XMLTV':f.guide?'自动识别':'未设置',()=>form(false,f)));
        if (f.enabled && f.guide) rows.push(row('仅更新节目表',null,()=>refreshGuide(f),null,'tint'));
    }
    rows.push(picker('自动更新',{0:'手动',6:'每 6 小时',12:'每 12 小时',24:'每天',48:'每两天'},f.hours,
        hours=>save('hours',{id,hours:Number(hours)})));
    show(f.name,null,null,list(...rows),foot('自动更新在 OTV 打开时进行。'),
        list(row('编辑订阅',null,()=>form(f.proxy,f)),row('立即更新',null,
            ()=>save('update',{id},null,'电视正在更新…'),null,'tint')),
        list(row('删除订阅',null,()=>show('删除订阅','删除',()=>save('delete',{id}),
            list(row(f.name,'将从电视移除此订阅及其中的全部内容。'))),null,'danger')));
}
function refreshGuide(feed) {
    return task(async()=>{
        await api('refreshGuide',{id:feed.id});
        dismiss();
        if (tab==='guide') programGuide();
        return '已更新 '+feed.name+' 的节目表';
    },'正在更新节目表…','更新失败，请检查节目表来源和频道 ID。');
}
function form(proxy,old=null,draft={}) {
    const name = field('名称',draft.name??old?.name??'','可选');
    const link = field('订阅链接',draft.url||'',old?'留空保留原链接':'粘贴 https://…','url');
    const xml = field('XMLTV 节目表',draft.guide||'',old?.custom?'留空保留原地址':'留空自动识别','url');
    const http = toggle('允许未加密的 HTTP 视频',draft.http??old?.http);
    const reset = toggle('恢复自动识别节目表',draft.resetGuide);
    const inputs = [name.label,link.label];
    if (!proxy) {
        inputs.push(xml.label);
        if (old?.custom) inputs.push(reset.label);
        inputs.push(http.label);
    }
    show((old?'编辑':'添加')+(proxy?' Clash':' IPTV')+' 订阅','预览',() => {
        const data = {id:old?.id,proxy,name:name.input.value.trim(),url:link.input.value.trim(),
            guide:xml.input.value.trim(),http:http.input.checked,resetGuide:reset.input.checked};
        if (!data.url && !old) { link.input.focus(); toast('请粘贴订阅链接'); return; }
        if ([data.url,data.guide].some(v=>v && !/^https:\/\//i.test(v))) { toast('请使用 HTTPS 链接'); return; }
        task(async () => {
            const preview = await api('preview',data);
            const rows = [row(preview.name,null,null,preview.count+(proxy?' 个节点':' 个频道'))];
            if (!proxy) rows.push(row('已跳过',null,null,String(preview.skipped)),
                row('节目表',null,null,preview.guide?'已检测到':'未设置'));
            show('确认订阅','保存',()=>save('confirm',{receipt:preview.receipt}),list(...rows),
                ...(proxy?[foot('首次添加将启用自动代理线路。')]:[]),
                list(row('返回编辑',null,()=>form(proxy,old,data),null,'tint')));
        },'电视正在读取订阅…','无法读取订阅。请检查链接、网络线路和订阅格式。');
    },list(...inputs),foot(old?'为保护凭证，已有链接不会回传。只需填写要替换的地址。':
        '订阅链接可能包含账号凭证，请只添加信任的来源。'));
}

function position(index,count) {
    const fieldRow = field('排列位置',String(index+1),'','number');
    Object.assign(fieldRow.input,{min:1,max:count,step:1,required:true});
    return fieldRow;
}
function groups() {
    if (!state.groups.length) {
        content.append(list(row('暂无分组','添加带有分组信息的 IPTV 订阅后即可管理。',()=>navigate('feeds'))));
        return;
    }
    const counts = new Map();
    for (const c of state.channels) counts.set(c.group,(counts.get(c.group)||0)+1);
    const rows = state.groups.map((g,index) => {
        const line = row(g.alias||g.name,(counts.get(g.name)||0)+' 个频道',() => {
            const alias = field('分组名称',g.alias||'',g.name);
            const order = position(index,state.groups.length);
            const visible = toggle('在电视分组菜单中显示',!g.hidden);
            show(g.alias||g.name,'保存',()=>{
                if (!order.input.reportValidity()) return;
                save('group',{name:g.name,index:Number(order.input.value)-1,alias:alias.input.value.trim(),
                    hidden:!visible.input.checked});
            },list(alias.label,order.label,visible.label),foot('名称留空可恢复订阅中的原名。隐藏分组不会删除其中的频道。'));
        },g.hidden?'已隐藏':'');
        line.prepend(el('span','badge '+(g.hidden?'dim':''),index+1));
        return line;
    });
    content.append(list(...rows),foot('点按分组可重命名、调整位置或从电视分组菜单隐藏。'));
}
function channelSettings(c,index) {
    const fav = toggle('我的收藏',c.favorite);
    const visible = toggle('在电视显示',!c.hidden);
    const order = position(index,state.channels.length);
    const name = field('频道名称',c.name===c.original?'':c.name,c.original);
    const xml = field('节目表 ID',c.xml||'',c.tvg||'自动匹配');
    const controls = [list(name.label,fav.label,visible.label,order.label,xml.label),
        list(...(c.hidden?[]:[row('在电视播放',null,()=>remote('select',c.id),null,'tint')]),
            row('频道台标',null,()=>logoForm(c),c.art?'自定义':'默认'))];
    if (c.merged) controls.push(list(row('拆分播放源',c.streams+' 个播放地址',
        ()=>save('batch',{ids:[c.id],operation:'split'}),null,'tint')));
    if (c.feed!=='0') controls.push(list(
        row(c.streams>1?'比较播放源':'检测播放源','按电视首选线路读取媒体数据',()=>probes.selected([c]),null,'tint'),
        row('播放线路',null,
        ()=>routes({id:c.id,channel:true},c.route),routeName(c.route))));
    show(c.name,'保存',()=>{
        if (!order.input.reportValidity()) return;
        const to = Number(order.input.value)-1;
        save('channel',{id:c.id,name:name.input.value.trim(),xml_id:xml.input.value.trim(),
            favorite:fav.input.checked===c.favorite ? undefined : fav.input.checked,
            hidden:!visible.input.checked===c.hidden ? undefined : !visible.input.checked,
            index:to===index ? undefined : to});
    },...controls,foot('名称留空恢复原名。节目表 ID 在下次导入时生效。台标和线路单独保存。'));
}
function updatePlayingTiles() {
    for (const tile of content.querySelectorAll('.agrid .atile')) {
        const c=state.channels[tile.dataset.index];
        const current=c.id===state.current;
        if (tile.classList.contains('now')!==current) {
            tile.classList.toggle('now',current);
            tile.querySelector('.corner').textContent=current?'正在播放':c.feed==='0'?'DTMB':'IPTV';
        }
    }
}
function channels(editing) {
    if (!state.channels.length) {
        content.append(list(row('暂无频道','添加 IPTV 订阅或在电视上完成地面搜台。',()=>navigate('feeds'))));
        return;
    }
    const search = el('input','search');
    search.type='search';
    search.value=query;
    search.placeholder='搜索频道、台号或分组';
    const batch = editing ? batchEditor() : null;
    const filters = el('div','filters'), grid = el('div','agrid'), more = list();
    more.classList.add('more');
    const options = [['all','全部'],['favorite','收藏'],...(editing?[['hidden','已隐藏']]:[]),['0','DTMB'],
        ...state.feeds.filter(f=>!f.proxy&&f.enabled).map(f=>[f.id,f.name])];
    if (!options.some(([key])=>key===filter)) filter='all';
    const aliases = new Map(state.groups.map(g=>[g.name,g.alias||g.name]));
    function fill() {
        filters.replaceChildren(...options.map(([key,name]) => {
            const b = el('button',key===filter?'selected':'',name);
            b.onclick = () => { filter=key; limit=60; fill(); };
            return b;
        }));
        const tiles = [];
        let count = 0;
        const q = query.toLowerCase().trim();
        state.channels.forEach((c,index) => {
            if (!editing && c.hidden) return;
            if (filter!=='all' && !(filter==='favorite'?c.favorite:filter==='hidden'?c.hidden:c.feed===filter)) return;
            if (q && !(c.name+' '+c.number+' '+(aliases.get(c.group)||'')).toLowerCase().includes(q)) return;
            if (++count>limit) return;
            const current = c.id===state.current;
            const tile = el('button','atile'+(c.hidden?' dim':'')+(current?' now':''));
            tile.dataset.index=String(index);
            const face = el('span','tpic',c.number||c.name.slice(0,3));
            face.append(el('span','corner',c.hidden?'已隐藏':current?'正在播放':c.feed==='0'?'DTMB':'IPTV'));
            if (c.favorite) face.append(el('span','star','★'));
            append(tile,face,el('span','n',c.name));
            if (editing) batch.bind(tile,c,()=>channelSettings(c,index));
            else tile.onclick=()=>remote('select',c.id);
            tiles.push(tile);
        });
        grid.replaceChildren(...tiles);
        if (!tiles.length) grid.append(foot('没有匹配的频道'));
        more.hidden=count<=limit;
        more.replaceChildren(row('再显示 '+Math.min(60,Math.max(count-limit,0))+' 个频道',null,()=>{
            limit+=60; fill();
        },null,'tint center'));
    }
    search.oninput=()=>{ query=search.value; limit=60; fill(); };
    fill();
    content.append(search,filters);
    if (editing) {
        dragSort(grid);
        content.append(batch.bar);
    }
    content.append(grid,more,foot(editing?'长按频道后拖动可调整顺序。点按可收藏、隐藏、设置位置或更换线路。':'点按频道即可在电视上播放。'));
}
function dragSort(grid) {
    let gesture=null, blockClickUntil=0;
    function cancel() {
        if (!gesture) return;
        clearTimeout(gesture.timer);
        gesture.tile.classList.remove('lift');
        gesture.target?.classList.remove('target');
        grid.classList.remove('sorting');
        gesture=null;
    }
    grid.addEventListener('contextmenu',e=>e.preventDefault());
    grid.addEventListener('click',e=>{
        if (performance.now()<blockClickUntil) { e.stopPropagation(); e.preventDefault(); }
    },true);
    grid.addEventListener('pointerdown',e=>{
        const tile=e.target.closest('.atile');
        if (!tile || tile.hasAttribute('aria-pressed') || !e.isPrimary || e.button!==0) return;
        cancel();
        gesture={tile,x:e.clientX,y:e.clientY,id:e.pointerId};
        gesture.timer=setTimeout(()=>{
            gesture.active=true;
            tile.setPointerCapture(gesture.id);
            tile.classList.add('lift');
            grid.classList.add('sorting');
        },350);
    });
    grid.addEventListener('touchmove',e=>{ if (gesture?.active) e.preventDefault(); },{passive:false});
    grid.addEventListener('pointermove',e=>{
        if (!gesture || gesture.id!==e.pointerId) return;
        if (!gesture.active) {
            if (Math.hypot(e.clientX-gesture.x,e.clientY-gesture.y)>8) cancel();
            return;
        }
        gesture.target?.classList.remove('target');
        gesture.target=document.elementFromPoint(e.clientX,e.clientY)?.closest('.atile');
        if (gesture.target!==gesture.tile) gesture.target?.classList.add('target');
    });
    grid.addEventListener('pointercancel',cancel);
    grid.addEventListener('pointerup',()=>{
        if (gesture?.active) {
            blockClickUntil=performance.now()+500;
            if (gesture.target && gesture.target!==gesture.tile) {
                save('channel',{id:state.channels[gesture.tile.dataset.index].id,index:Number(gesture.target.dataset.index)});
            }
        }
        cancel();
    });
}

task(async () => {
    if (ticket) {
        await pair(ticket);
    } else {
        try { auth=localStorage.getItem('otv'); } catch {}
    }
    if (!auth) { end(); return; }
    await read();
    if (initial?.startsWith('edit-')) {
        const feed = state.feeds.find(f=>f.id===initial.slice(5));
        navigate(feed?.proxy?'proxy':'feeds');
        if (feed) form(feed.proxy,feed);
    } else {
        navigate(initial==='clash'?'proxy':Object.prototype.hasOwnProperty.call(tabs,initial)?initial:'home');
        if (initial==='clash'||initial==='add') form(initial==='clash');
    }
},'正在连接电视…','暂时无法读取设置，请保持电视打开 OTV 并刷新页面。');
