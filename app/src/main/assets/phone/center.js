'use strict';

// Home refreshes only a small now-playing snapshot. Navigation invalidates stale responses.
let homeTimer, homeRequest = 0, guideRequest = 0;
let guideDay = 0, guideChannel = '', guideQuery = '';
const qualityNames = {0:'自动',480:'480p',720:'720p',1080:'1080p',2160:'2160p'};
const languageNames = {'':'自动',zh:'中文',yue:'粤语',en:'英语',ja:'日语',ko:'韩语'};
const clockNames = {0:'关闭',1:'左上角',2:'右上角'};
const intervalNames = {0:'手动',6:'每 6 小时',12:'每 12 小时',24:'每天',48:'每两天'};
const segments = (choices,value,onChange) => {
    const box = el('div','segments');
    for (const [key,text] of Object.entries(choices)) {
        const button = el('button',String(value)===key?'active':'',text);
        button.onclick = ()=>onChange(key);
        box.append(button);
    }
    return box;
};
function timeText(ms,date=false) {
    const options = {hour:'2-digit',minute:'2-digit',hour12:false,timeZone:state.options.zone};
    if (date) Object.assign(options,{month:'numeric',day:'numeric'});
    try { return new Date(ms).toLocaleString('zh-CN',options); }
    catch { delete options.timeZone; return new Date(ms).toLocaleString('zh-CN',options); }
}
function meter(value,max) {
    const bar = el('progress');
    bar.max = Math.max(1,max);
    bar.value = Math.max(0,value);
    return bar;
}
function remote(key,id) {
    return task(async ()=>{
        const value = await api('remote',{key,id});
        state.current=value.id||'';
        dismiss();
        if (tab==='channels') updatePlayingTiles();
        else if (key==='select') navigate('home');
        else if (tab==='home') home(value);
    },'正在操作电视…');
}
function home(data,passive=false) {
    const request = ++homeRequest;
    clearTimeout(homeTimer);
    if (!data) {
        if (!content.firstChild) content.append(foot('正在读取当前节目…'));
        const active=()=>!ended && tab==='home' && request===homeRequest;
        api('live',{passive}).then(async value=>{
            if (!active()) return;
            // Fetch the full lineup only after a change on the TV. Never overwrite a newer phone edit.
            if (value.revision!==state.options.revision && !busy && sheet.hidden) {
                const previous=state;
                const updated=await api('state',{passive});
                if (!active()) return;
                if (!busy && sheet.hidden && state===previous) state=updated;
            }
            home(value);
        }).catch(()=>{
            if (ended || tab!=='home' || request!==homeRequest) return;
            content.replaceChildren(list(row('重新连接','请保持 OTV 在前台。',()=>home())));
        });
        return;
    }
    state.current=data.id||'';
    const card=el('div','playing'), p=data.program;
    card.append(el('div','live',data.id ? (data.playing?'● 正在播放':'当前频道')+'  ·  '+(data.iptv?'IPTV':'DTMB') : 'OTV'),
        el('h2','',data.label||'还没有可播放的频道'));
    if (p) card.append(el('p','',p.title),meter(data.now-p.start,p.end-p.start),
        el('p','',timeText(p.start)+' – '+timeText(p.end)+(data.next?'   下一档 · '+data.next:'')));
    const controls=el('div','remote');
    for (const [key,text] of data.id ? [['previous','‹ 上一台'],data.panel?['back','收起菜单']:['guide','电视节目表'],['next','下一台']] :
        [['add','添加 IPTV 订阅'],['manage','频道管理']]) {
        const b=el('button','',text);
        b.onclick=()=>key==='add'?form(false):key==='manage'?navigate('manage'):remote(key);
        controls.append(b);
    }
    card.append(controls);
    const shortcuts=list(row('节目提醒','查看和取消已预约节目',()=>reminderList(),String(data.reminders.length)),
        row('使用统计',null,()=>statistics()),row('播放诊断',null,diagnostics));
    const existing = content.querySelectorAll('.quick');
    const positions = Array.from(existing,node=>node.scrollLeft);
    content.replaceChildren(card);
    const byId=new Map(state.channels.filter(c=>!c.hidden).map(c=>[c.id,c]));
    for (const [name,items] of [['我的收藏',state.channels.filter(c=>c.favorite&&!c.hidden)],
            ['最近观看',data.recent.split(',').map(id=>byId.get(id)).filter(Boolean)]]) {
        if (!items.length) continue;
        const belt=el('div','quick');
        for (const c of items.slice(0,24)) {
            const b=el('button','',c.name);
            b.prepend(el('small','',c.number+'  ·  '+(c.feed==='0'?'DTMB':'IPTV')));
            b.onclick=()=>remote('select',c.id);
            belt.append(b);
        }
        content.append(title(name),belt);
    }
    content.querySelectorAll('.quick').forEach((node,i)=>node.scrollLeft=positions[i]||0);
    content.append(title('常用功能'),shortcuts);
    function poll() {
        if (ended || tab!=='home' || request!==homeRequest) return;
        if (document.hidden || busy || !sheet.hidden) homeTimer=setTimeout(poll,5000);
        else home(undefined,true);
    }
    homeTimer=setTimeout(poll,10000);
}
function reminderList() {
    task(async()=>{
        const data=await api('live');
        const selected=new Set();
        const rows=data.reminders.map((r,i)=>toggle(r.title+' · '+timeText(r.start,true)+' '+r.channel,
            false,undefined));
        const controls=rows.map((entry,i)=>{
            entry.input.onchange=()=>entry.input.checked?selected.add(i):selected.delete(i);
            return entry.label;
        });
        if (!rows.length) { show('节目提醒',null,null,foot('暂无预约。请在节目表中选择未来节目。')); return; }
        show('节目提醒','移除',()=>{
            if (!selected.size) { toast('请选择要移除的提醒'); return; }
            const items=Array.from(selected,i=>({id:data.reminders[i].id,start:data.reminders[i].start}));
            show('移除 '+items.length+' 个提醒？','确认',()=>task(async()=>{
                const value=await api('cancelReminders',{items});
                dismiss();
                if (tab==='guide') programGuide();
                else if (tab==='home') home(value);
                return '已取消提醒';
            }),foot('只移除刚才选中的节目。'));
        },foot('勾选需要取消的节目，然后点移除。'),list(...controls));
    },'正在读取提醒…');
}
function selectChannel(text,current,choose,iptvOnly=false) {
    const input=el('input','search'), results=list();
    input.type='search';
    input.placeholder='搜索频道名称或台号';
    function fill() {
        const q=input.value.trim().toLowerCase();
        const matches=state.channels.filter(c=>!c.hidden && (!iptvOnly || c.streams>0) && (c.name+' '+c.number).toLowerCase().includes(q));
        results.replaceChildren(...matches.slice(0,80).map(c=>row(c.number+'  '+c.name,c.feed==='0'?'DTMB':c.group,
            ()=>choose(c.id),current===c.id?'✓':'')));
        if (matches.length>80) results.append(row('继续输入缩小范围'));
        if (!matches.length) results.append(row('没有匹配的频道'));
    }
    input.oninput=fill;
    fill();
    show(text,null,null,input,results);
}
function programGuide() {
    const seq=++guideRequest;
    const available=state.channels.filter(c=>!c.hidden);
    let channel=available.find(c=>c.id===guideChannel)||available.find(c=>c.id===state.current)||available[0];
    guideChannel=channel?.id||'';
    const search=el('input','search');
    search.type='search';
    search.placeholder='搜索当天所有频道和节目';
    search.value=guideQuery;
    const dates={};
    for (let n=-14;n<=7;n++) {
        const day=new Date(state.options.today+'T12:00:00Z');
        day.setUTCDate(day.getUTCDate()+n);
        dates['d'+n]=(n===0?'今天 · ':n===1?'明天 · ':'')+day.toISOString().slice(5);
    }
    const table=el('div','');
    const actions=el('div','actions');
    const xml=el('button','link','节目表来源'), reminders=el('button','link','管理提醒');
    xml.onclick=sourceList;
    reminders.onclick=reminderList;
    actions.append(xml,reminders);
    content.replaceChildren(actions);
    if (!channel) { content.append(foot('请先添加频道。')); return; }
    content.append(list(row('频道',null,()=>selectChannel('节目表频道',guideChannel,id=>{
        guideChannel=id; guideQuery=''; dismiss(); programGuide();
    }),channel.name),picker('日期',dates,'d'+guideDay,key=>{ guideDay=Number(key.slice(1)); programGuide(); })),search,table);
    let timeout, revision=0, showEarlier=false;
    async function load() {
        if (tab!=='guide' || seq!==guideRequest || ended) return;
        const token=++revision;
        try {
            const value=await api('schedule',{id:guideChannel,day:guideDay,q:guideQuery});
            if (tab!=='guide' || seq!==guideRequest || token!==revision || ended) return;
            const rows=value.items.map(item=>{
                const live=item.start<=value.now && item.end>value.now;
                const future=item.start>value.now;
                const line=row(item.title,(guideQuery?item.channel+' · ':'')+timeText(item.start)+' – '+timeText(item.end),
                    ()=>show(item.title,live?'播放':future?(item.marked?'取消提醒':'提醒我'):null,
                        live?()=>remote('select',item.id):future?()=>task(async()=>{
                            await api('reminder',{id:item.id,start:item.start,enabled:!item.marked});
                            dismiss(); await load();
                            return item.marked?'已取消提醒':'已添加电视提醒';
                        }):null,
                        foot(item.channel+' · '+timeText(item.start,true)+' – '+timeText(item.end)),
                        foot(item.description||'暂无节目简介'),
                        ...(future?[foot('电视在 OTV 前台播放其他频道时会提示切台。')]:[])),
                    live?'直播中':item.marked?'已预约':'');
                if (live||item.marked) line.querySelector('.val').classList.add('marked');
                return line;
            });
            table.replaceChildren();
            if (value.missing.length) table.append(list(row('缺少节目表的频道',null,
                ()=>missingChannels(value.missing),String(value.missing.length))));
            table.append(title(value.date));
            const first=guideDay===0 && !guideQuery && !showEarlier
                ? value.items.findIndex(item=>item.end>value.now) : 0;
            if (first>0) {
                const earlier=row('展开今天早些时候的节目',null,()=>{
                    showEarlier=true;
                    earlier.replaceWith(...rows.slice(0,first));
                },String(first),'tint');
                table.append(list(earlier,...rows.slice(first)));
            } else table.append(rows.length?list(...rows):foot('没有匹配的节目。'));
            if (rows.length===250) table.append(foot('已显示前 250 条，请缩小搜索范围。'));
        } catch { if (token===revision) table.replaceChildren(foot('节目表读取失败，请重新选择日期。')); }
    }
    search.oninput=()=>{
        revision++;
        guideQuery=search.value.trim();
        clearTimeout(timeout);
        timeout=setTimeout(load,300);
    };
    load();
}
function missingChannels(ids) {
    const missing=new Set(ids);
    const rows=list(), input=el('input','search');
    input.type='search';
    input.placeholder='搜索缺少节目表的频道';
    input.oninput=()=>{
        const q=input.value.toLowerCase();
        rows.replaceChildren(...state.channels.filter(c=>missing.has(c.id)&&c.name.toLowerCase().includes(q))
            .slice(0,100).map(c=>row(c.name,c.xml||c.tvg||'填写节目表 ID',
                ()=>channelSettings(c,state.channels.indexOf(c)))));
    };
    input.oninput();
    show('缺少节目表',null,null,input,rows);
}
async function upload(kind,file,extra={}) {
    const response=await fetch('/upload',{method:'POST',headers:{'Content-Type':'application/octet-stream',
        'X-OTV':auth,'X-OTV-File':kind,...extra},body:file});
    if (response.status===403) end();
    if (!response.ok) throw Error('upload');
    return response.json();
}
function fileField(label,accept) {
    const input=el('input');
    input.type='file';
    input.accept=accept;
    return {input,label:append(el('label','item field',label),input)};
}
function sourceList() {
    const sources=state.options.sources;
    const rows=sources.map(f=>row(f.name,(f.failed?'上次更新失败 · ':'')+timeText(f.updated,true),
        ()=>sourceForm(f),intervalNames[f.hours]));
    rows.push(row('添加 XMLTV 链接',null,()=>sourceForm(),null,'tint'),
        row('上传 XML 或 XML.GZ 文件',null,()=>sourceForm(null,true),null,'tint'));
    const feeds=state.feeds.filter(f=>f.enabled&&!f.proxy&&f.guide);
    show('节目表来源',null,null,title('独立来源'),list(...rows),
        foot('独立来源匹配全部频道。各 IPTV 订阅自带的节目表请在「订阅」中编辑。'),
        ...(feeds.length?[title('订阅自带的节目表'),list(...feeds.map(f=>row(f.name,null,()=>refreshGuide(f),'立即更新')))]:[]));
}
function sourceForm(source=null,local=false) {
    const name=field('名称',source?.name||'','例如 香港节目表');
    const url=field('XMLTV 链接','',source?'留空使用原地址':'https://…','url');
    const file=fileField('XML 或 XML.GZ，最大 8 MB','.xml,.gz');
    const shift=field('偏移分钟',String(source?.shift||0),'0','number');
    Object.assign(shift.input,{min:-840,max:840,step:1,required:true});
    let hours=source?.hours??24;
    const frequency=picker('自动更新',intervalNames,hours,key=>{
        hours=Number(key); frequency.querySelector('.val').textContent=intervalNames[key];
    });
    const fields=local?[file.label]:[name.label,url.label,frequency];
    show(local?'上传节目表':'XMLTV 来源',local?'导入':'更新',()=>{
        if (!shift.input.reportValidity()) return;
        const offset=Number(shift.input.value);
        const data=file.input.files[0];
        if (local && (!data||data.size>8388608)) { toast('请选择不超过 8 MB 的节目表文件'); return; }
        if (!local && (!source || url.input.value.trim()) && !/^https:\/\//i.test(url.input.value.trim())) {
            url.input.focus(); toast('请填写 HTTPS 节目表链接'); return;
        }
        task(async()=>{
            const outcome=local?await upload('xml',data,{'X-OTV-Shift':String(offset)}):
                await api('xmlSave',{id:source?.id,name:name.input.value,url:url.input.value.trim(),hours,shift:offset});
            await read(); dismiss(); render();
            return '已匹配 '+outcome.matched+' 个频道';
        },'正在导入节目表…','导入失败或未匹配到频道。请检查格式和频道 ID。');
    },list(...fields,shift.label),foot('正数推迟节目时间，负数提前。独立来源在 OTV 打开期间自动更新。'),
    ...(source?[list(row('移除来源',null,()=>show('移除此节目表来源？','移除',
        ()=>save('xmlDelete',{id:source.id}),foot('已缓存的节目保留到过期。')),null,'danger'))]:[]));
}

function settingsPage() {
    const o=state.options, startup=state.channels.find(c=>c.id===o.startup&&!c.hidden);
    const pref=(key,value)=>save('preference',{key,value:String(value)});
    const display=[picker('直播时钟',clockNames,o.clock,v=>pref('clock',v)),
        picker('电视语言',{'':'跟随系统','zh-Hans':'简体中文','zh-Hant':'繁體中文',en:'English'},o.language,value=>{
            if (value===o.language) return;
            show('更改电视语言','更改',()=>task(async()=>{
                await api('preference',{key:'language',value});
                dismiss();
                return '电视正在重新加载，请稍后刷新页面。';
            }),foot('OTV 会重新加载界面。更改后请刷新页面。'));
        })];
    if (o.xiaomi) display.push(toggle('小米音频兼容',o.compat,v=>pref('compat',v)).label);
    content.append(title('电视与播放'),list(
        row('启动频道',null,()=>show('启动频道',null,null,list(
            row('上次播放的频道',null,()=>pref('startup','-1'),!startup?'✓':''),
            row('指定频道',null,()=>selectChannel('启动频道',o.startup,id=>pref('startup',id)),startup?.name))),
            startup?.name||'上次播放的频道'),...display),
        title('IPTV 默认偏好'),list(
            picker('清晰度上限',qualityNames,o.quality,v=>pref('quality',v)),
            picker('音轨语言',languageNames,o.audio,v=>pref('audio',v)),
            picker('字幕语言',{...languageNames,off:'关闭'},o.text,v=>pref('text',v))),
        foot('取决于直播源提供的轨道。仍可用遥控器临时切换。'),
        title('管理'),list(row('使用统计',null,()=>statistics()),row('播放诊断',null,diagnostics),
            row('备份与恢复',null,backupPage),row('使用帮助',null,helpPage),
            row('关于 OTV',o.version,aboutPage)),title('连接'),list(row('管理手机连接',state.device,()=>$('#session').click())));
}
function aboutPage() {
    show('关于 OTV',null,null,list(row('设备',state.device),row('系统','Android '+state.options.android),
        row('版本',state.options.version),row('开源组件','OTV · MIT / Mihomo · GPLv3 / Media3 · Apache 2.0')),
        foot('手机管理界面参考 Aerial TV。许可信息可在连接管理中查看。'));
}
function helpPage() {
    show('使用帮助',null,null,list(row('首次添加频道','打开「订阅」粘贴 IPTV 列表，先预览再保存。网络受限时可先添加 Clash 节点。'),
        row('切台','首页轻点收藏或最近观看。电视上下换台，确认打开频道栏，右键打开节目表。'),
        row('整理频道','频道页点按即可换台。选择「编辑」后可长按拖动排序，点按修改。批量操作可以移动分组或合并同一订阅的备用源。'),
        row('匹配节目表','在频道详情填写 XMLTV ID，重新更新节目表。注意检查电视的时区。'),
        row('节目提醒','在节目表中点按未来节目。提醒只在 OTV 前台观看其他频道时触发。'),
        row('网络与隐私','仅在 OTV 前台运行时可连接。HTTP 明文传输，请只在可信内网使用。')));
}
function duration(ms) {
    if (!ms) return '0 分钟';
    if (ms<60000) return Math.ceil(ms/1000)+' 秒';
    return (ms>=3600000?Math.floor(ms/3600000)+' 小时 ':'')+Math.floor(ms/60000%60)+' 分钟';
}
function statistics(days=7,dimension='CHANNEL') {
    task(async()=>{
        const report=await api('usage',{days,dimension});
        const choices={CHANNEL:'观看频道排行',DATE:'每日使用时长',WEEKDAY:'星期分布',HOUR:'时段分布',STATE:'使用状态'};
        const values=report.bars;
        const max=values.reduce((m,b)=>Math.max(m,b.ms),0);
        const labels={idle:'未播放',live:'正在观看'};
        const chart=list();
        let shown=0;
        function more() {
            chart.querySelector('button')?.remove();
            for (const b of values.slice(shown,shown+40)) {
                let text=b.label;
                if (dimension==='HOUR') text=String(b.label).padStart(2,'0')+':00';
                if (dimension==='WEEKDAY') text='星期'+'一二三四五六日'[Number(b.label)-1];
                if (dimension==='STATE') text=labels[b.label]||text;
                const line=el('div','item stats');
                line.append(el('span','val',duration(b.ms)),el('span','',text),meter(b.ms,max));
                chart.append(line);
            }
            shown+=40;
            if (shown<values.length) chart.append(row('查看更多',null,more,null,'tint center'));
        }
        more();
        show('使用统计',null,null,segments({1:'今天',7:'近 7 天',30:'近 30 天'},days,n=>statistics(Number(n),dimension)),
            list(row('使用时长',null,null,duration(report.total)),row('实际观看',null,null,duration(report.watching)),
                picker('统计维度',choices,dimension,d=>statistics(days,d))),
            title(choices[dimension]),values.length?chart:foot('这段时间没有记录。'),
            foot('频道排行只计入实际观看。日期、星期和时段包括 OTV 前台未播放的时间。'));
    },'正在读取电视统计…');
}
function diagnostics() {
    task(async()=>{
        const live=await api('diagnostics');
        const lines=[state.options.version,state.device+' · Android '+state.options.android,
            live.label||'尚未选择频道',live.playing?'正在播放':'未播放'];
        if (live.details) {
            const d=live.details;
            lines.push(d.route+' · 播放源 '+d.source);
            if (d.video) lines.push(d.video+' · '+d.width+' × '+d.height);
            if (d.audio) lines.push(d.audio);
            if (d.first) lines.push('首帧 '+d.first+' ms');
            lines.push('缓冲 '+d.stalls+' 次','区间下载速率 '+(d.bps/1e6).toFixed(2)+' Mbps');
            if (d.error) lines.push(d.error);
        } else if (live.diagnostics) lines.push('DTMB '+live.badge,live.diagnostics);
        const text=lines.join('\n').replace(/(?:https?|[a-z0-9+.-]+):\/\/\S+/ig,'[地址已隐藏]')
            .replace(/(token|password|authorization|secret|key)\s*[:=]\s*[^\s]+/ig,'[凭证已隐藏]');
        const channel=live.iptv && state.channels.find(c=>c.id===live.id);
        show('播放诊断',null,null,el('pre','report',text),
            list(...(channel?[row('检测当前频道的播放源',null,()=>probes.selected([channel]),null,'tint')]:[]),
            row('刷新',null,diagnostics,null,'tint'),row('复制诊断信息',null,async()=>{
                try { await navigator.clipboard.writeText(text); toast('已复制'); }
                catch { toast('请长按诊断文字复制'); }
            },null,'tint')),foot('仅显示设备和播放状态。下载速率按两次读取之间的传输量计算。'));
    },'正在读取播放状态…');
}
function backupPage() {
    const file=fileField('选择配置文件（最大 2 MB）','.json');
    show('备份与恢复',null,null,list(row('下载配置备份',null,()=>task(async()=>{
        const data=await api('backup');
        const blob=new Blob([JSON.stringify(data)],{type:'application/json'});
        if (blob.size>2097152) return '配置超过 2 MB，请减少频道后重试';
        const url=URL.createObjectURL(blob);
        const link=el('a');
        link.href=url; link.download='OTV-'+state.options.today+'.json';
        document.body.append(link); link.click(); link.remove();
        setTimeout(()=>URL.revokeObjectURL(url),30000);
        return '已请求下载，请妥善保存文件';
    },'正在整理配置…'),null,'tint')),
    foot('包含当前频道的顺序、收藏、隐藏、别名、分组、节目表 ID、启动频道、时钟和播放偏好。文件为明文，不含订阅链接、代理、台标文件、合并关系、提醒或使用记录。'),
    title('恢复配置'),list(file.label,row('恢复到这台电视',null,()=>{
        const selected=file.input.files[0];
        if (!selected || selected.size>2097152) { toast('请选择不超过 2 MB 的备份'); return; }
        show('恢复配置？','确认恢复',()=>task(async()=>{
            const {matched,total}=await upload('restore',selected);
            dismiss();
            try { await read(); render(); }
            catch { return ended?'':'配置已恢复，请刷新手机页面'; }
            show('恢复完成',null,null,foot('已应用播放偏好，恢复了 '+matched+' / '+total+' 个频道的设置。'),
                ...(matched<total?[foot('跳过了 '+(total-matched)+' 个找不到或无法唯一识别的频道。请检查订阅名称和频道列表。')]:[]));
        },'正在恢复…','恢复失败，请检查文件格式，并避免在恢复时用遥控器编辑频道。'),
        foot('将覆盖播放偏好及匹配频道的设置。更换电视时请先添加同名订阅或完成搜台，未匹配的频道不会恢复。'));
    },null,'tint')));
}
function logoForm(c) {
    const url=field('图片链接','','https://…','url');
    const file=fileField('从手机选择图片（最大 2 MB）','image/png,image/jpeg,image/webp');
    show('频道台标','保存',()=>{
        const image=file.input.files[0];
        if (!image && !url.input.value.trim()) { toast('请选择图片或填写 HTTPS 地址'); return; }
        if (image?.size>2097152) { toast('请选择不超过 2 MB 的图片'); return; }
        task(async()=>{
            if (image) await upload('logo',image,{'X-OTV-Id':c.id});
            else await api('logo',{id:c.id,url:url.input.value.trim()});
            await read(); dismiss(); render();
            return '已更新台标';
        },'正在处理图片…','图片读取失败，请检查格式和大小。');
    },list(file.label,url.label),foot('优先使用手机选择的图片。电视保存缩小后的本地副本。'),
    ...(c.art?[list(row('恢复原台标',null,()=>save('logo',{id:c.id}),null,'tint'))]:[]));
}
function batchEditor() {
    let picking=false;
    const ids=new Set(), bar=el('div','actions');
    const start=el('button','link','批量管理'), done=el('button','link','');
    bar.append(start,done);
    function display() {
        start.textContent=picking?'取消选择':'批量管理';
        done.textContent=picking?'操作 · '+ids.size:'';
        done.disabled=!ids.size;
        for (const tile of content.querySelectorAll('.atile')) {
            if (!picking) tile.removeAttribute('aria-pressed');
            else tile.setAttribute('aria-pressed',String(ids.has(state.channels[tile.dataset.index].id)));
        }
    }
    start.onclick=()=>{ picking=!picking; ids.clear(); display(); };
    done.onclick=()=>{
        const targets=state.channels.filter(c=>ids.has(c.id));
        const run=(operation,value='')=>save('batch',{ids:Array.from(ids),operation,value});
        const rows=[row('添加收藏',null,()=>run('favorite')),row('取消收藏',null,()=>run('unfavorite')),
            row('在电视显示',null,()=>run('show')),row('隐藏',null,()=>run('hide'))];
        if (targets.every(c=>c.feed!=='0')) {
            rows.push(row('移动至分组',null,()=>{
                const input=field('分组名称','','留空恢复原分组');
                show('移动至分组','保存',()=>run('category',input.input.value),list(input.label));
            }));
            if (targets.length>=2 && targets.length<=12 && targets.every(c=>!c.merged&&c.feed===targets[0].feed)) {
                rows.push(row('合并为备用源',null,()=>show('合并频道','合并',()=>run('merge'),
                    foot('保留「'+targets[0].name+'」，其他选中频道作为它的备用播放源。可在该频道详情中拆分。'))));
            }
            rows.push(row('检测播放源','逐个检测所选频道的首选源，可随时停止。',()=>probes.selected(targets)));
        }
        show('已选择 '+ids.size+' 个频道',null,null,list(...rows),foot('同一订阅的 2–12 个独立频道可合并，保留排序最前的频道。'));
    };
    return {bar,bind(tile,c,open) {
        if (picking) tile.setAttribute('aria-pressed',String(ids.has(c.id)));
        tile.onclick=()=>{
            if (!picking) { open(); return; }
            if (ids.has(c.id)) ids.delete(c.id);
            else if (ids.size<250) ids.add(c.id);
            else toast('每次最多选择 250 个频道');
            display();
        };
    }};
}
