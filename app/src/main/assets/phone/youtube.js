'use strict';

function youtubePage() {
    const input = field('视频','', '关键词或 YouTube 链接');
    input.input.maxLength = 2048;
    const target = el('div');
    const shelves = {QUEUE:'播放队列', LATER:'稍后观看', SAVED:'我的收藏', HISTORY:'观看历史', FOLLOWING:'本机订阅'};
    const send = (op, data={}) => api('youtube',{op,...data});

    function inspect(item, source) {
        const video = item.id;
        function action(text, op, shelf) {
            return row(text,null,()=>task(async()=>{
                await send(op,{video,shelf});
                dismiss();
                if (source && op==='remove') await load(source);
                return op==='play'?'已发送到电视':op==='remove'?'已移除':'已添加';
            },'正在发送…','操作失败，请检查视频链接、电视连接或列表容量。'));
        }
        const actions = list(action('在电视播放','play'));
        for (const shelf of ['QUEUE','LATER','SAVED']) {
            if (source!==shelf) actions.append(action('加入'+shelves[shelf],'add',shelf));
        }
        if(item.owner && source!=='FOLLOWING') actions.append(action('订阅作者','add','FOLLOWING'));
        if (source) actions.append(action('从'+shelves[source]+'移除','remove',source));
        show(item.title || 'YouTube 视频','完成',null,actions);
    }
    async function load(source, query) {
        const data = source ? await send('list',{shelf:source}) : await send('search',{query});
        if (tab!=='youtube') return;
        const rows = list();
        for (const item of data.items) {
            const meta = [item.author,item.live?'直播':item.duration,
                item.seconds?'已看至 '+Math.floor(item.seconds/60)+' 分 '+item.seconds%60+' 秒':''].filter(Boolean);
            rows.append(row(item.title,meta.join(' · '),()=>inspect(item,source)));
        }
        target.replaceChildren(title(shelves[source] || '搜索结果'),data.items.length?rows:foot('暂无视频'));
    }
    function submit(){
        const query = input.input.value.trim();
        if(!query) return input.setError('请输入关键词或粘贴视频链接');
        if(query.includes('://')) return inspect({id:query});
        if(query.length>120) return input.setError('关键词最多 120 个字符');
        task(()=>load(null,query),'正在搜索…','暂时无法搜索，请检查电视网络或直接粘贴视频链接。');
    }
    input.input.onkeydown = e=>{ if(e.key==='Enter' && !e.isComposing) submit(); };
    const links = el('div','quick');
    for(const [key,text] of Object.entries(shelves)){
        const b=el('button','',text);
        b.onclick=()=>task(()=>load(key),'正在读取…');
        links.append(b);
    }
    const route = state.tubeRoute==='proxy' ? '自动选节点' : routeName(state.tubeRoute);
    const transport = list(row('网络连接',state.tubeProxy ? '跟随 Clash 代理总开关' : '代理已关闭，YouTube 使用直连',
        ()=>navigate('proxy'),state.tubeProxy ? 'Mihomo' : '直连'));
    if (state.tubeProxy) transport.append(row('视频线路','搜索、封面、播放及字幕使用同一线路策略',
        ()=>routes({youtube:true},state.tubeRoute),route));
    content.append(transport,list(input.label,row('搜索或打开链接',null,submit,null,'tint')),
        foot('支持 youtube.com 与 youtu.be 的 HTTPS 视频链接。记录和收藏保存在这台电视上。'),
        links,target,list(row('电视返回直播',null,()=>task(async()=>{await send('tv');return '已返回直播';}))));
}
