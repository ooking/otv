'use strict';

// One in-flight request per phone session. Reports stay in this page and contain no stream URLs.
const probes = (() => {
    const reports = new Map();
    let running, serial=Date.now();
    const errors = {
        downgrade:'已拦截从 HTTPS 跳转至 HTTP，请更换播放源',
        cleartext:'分片使用 HTTP，订阅未允许明文视频',
        bridge:'HTTP 转发不可用', proxy:'请检查代理开关和节点', timeout:'连接超时',
        dns:'域名无法解析或地址受限', tls:'证书或安全连接异常', network:'连接失败或中断',
        limit:'订阅文件过大', format:'无法解析或没有可导入的内容', empty:'没有返回数据',
        page:'返回了网页或错误信息', manifest:'未找到可读的 HLS 分片',
        encrypted:'收到加密分片，请在电视播放确认', unknown:'收到数据，媒体格式待确认', changed:'订阅已变化，请刷新', stopped:'已停止'
    };
    const ms = value => value==null?'—':value+' ms';
    const category = a => a.ok?'ok':['unknown','encrypted'].includes(a.error)?'unknown':'failed';
    const reason = a => a.code ? 'HTTP '+a.code+({401:' · 需要授权',403:' · 访问被拒',404:' · 地址不存在',429:' · 请求过多'}[a.code]||'')
        : errors[a.error]||'检测未完成';
    const route = a => a.direct==null?'—':a.direct?'直连':a.node && a.node!=='proxy'?'代理 · '+a.node:'代理';
    const label = item => item.channel ? item.channel.name+(item.channel.streams>1?' · 源 '+((item.answer?.source??item.source??0)+1):'')
        : item.feed.name+' · 订阅';
    const available = f => state.channels.filter(c=>c.feed===f.id && !c.hidden);
    const elapsed = a => a.ok ? ms(a.ms) : category(a)==='unknown'?'待确认':'失败';
    const notes = '通过表示电视读到了媒体数据，实际画面和声音请用「在电视播放」确认。延时包含连接和读取清单、分片的时间。';
    function plan(feeds,mode) {
        const items=[];
        for (const feed of feeds) {
            items.push({feed});
            if (feed.proxy || !feed.enabled || mode==='link') continue;
            let channels=available(feed);
            if (mode==='quick' && channels.length>3) {
                channels=[channels[0],channels[Math.floor(channels.length/2)],channels[channels.length-1]];
            }
            for (const channel of channels) items.push({feed,channel});
        }
        return items;
    }
    function menu(feeds) {
        const f=feeds.length===1 ? feeds[0] : null;
        const proxy=feeds[0].proxy;
        const controls=[];
        if (!proxy) {
            const quick=plan(feeds,'quick');
            const count=quick.length-feeds.length;
            if (count) controls.push(row('快速检测','每个订阅抽查最多 3 个可见频道，共 '+count+' 个。',
                ()=>run(quick),null,'tint'));
            if (f && f.enabled && available(f).length>3) {
                const all=plan(feeds,'all');
                controls.push(row('检测所有可见频道','共 '+(all.length-1)+' 个，可能需要较长时间。',()=>
                    show('全量检测','开始',()=>run(all),foot('电视将逐个读取频道，每个最多等待约 8 秒。检测会消耗流量，可随时停止。'))));
            }
        }
        controls.push(row(proxy?'检测 Clash 订阅':'仅检测订阅链接',proxy?'直连读取配置并解析节点，不连接各节点。':'检查链接、响应时间和可导入的频道数。',
            ()=>run(plan(feeds,'link')),null,'tint'));
        if (f && report(f)) controls.push(row('查看上次结果',summary(f),()=>details(report(f))));
        show(f?f.name:'检测 '+feeds.length+' 个订阅',null,null,list(...controls),
            foot('仅在点击后由电视发起，逐个检测。检测不更新订阅，不更改播放线路。'),
            ...(proxy?[]:[foot('频道使用电视已加载的列表、首选播放源和首选线路。自动线路只测第一条，不尝试其他节点。'),foot(notes)]));
    }
    function selected(channels) {
        const feeds=new Map(state.feeds.map(f=>[f.id,f]));
        const items=channels.map(channel=>({channel,feed:feeds.get(channel.feed)}));
        if (items.length===1 && channels[0].streams>1) {
            const count=channels[0].streams;
            show('检测播放源',null,null,list(row('检测首选源',null,()=>run(items)),
                row('比较全部 '+count+' 个播放源','使用同一频道的首选线路，逐个检测。',()=>
                    run(Array.from({length:count},(_,source)=>({...items[0],source}))),null,'tint')),foot(notes));
        } else run(items);
    }
    function report(f) {
        const r=reports.get(f.id);
        return r && r.items[0].feed.updated===f.updated ? r : null;
    }
    function sampleStats(channels) {
        if (!channels.length) return '';
        const times=channels.filter(i=>i.answer.ok).map(i=>i.answer.ms).sort((a,b)=>a-b);
        const text='频道通过 '+times.length+'/'+channels.length;
        if (!times.length) return text;
        const mid=Math.floor(times.length/2);
        const median=Math.round((times[mid]+times[Math.floor((times.length-1)/2)])/2);
        return text+' · 中位 '+ms(median);
    }
    function summary(f) {
        const r=report(f);
        if (!r) return '';
        const a=r.items[0].answer;
        const channels=r.items.filter(i=>i.channel && i.answer);
        return [timeText(r.at),'订阅 '+(a.ok?ms(a.first):reason(a)),sampleStats(channels)].filter(Boolean).join(' · ');
    }
    function saveReports(items) {
        const groups=new Map();
        for (const item of items) {
            if (!item.answer) continue;
            if (!item.channel) groups.set(item.feed.id,{items:[],at:Date.now()});
            groups.get(item.feed.id)?.items.push(item);
        }
        for (const [id,group] of groups) reports.set(id,group);
        if (!ended && (tab==='feeds'||tab==='proxy')) render();
    }
    function stop() {
        const job=running;
        if (!job) return;
        running=null;
        if (job.ticket && auth) api('cancelProbe',{ticket:job.ticket}).catch(()=>{});
        if (!ended) saveReports(job.items);
    }
    function finish(job,message) {
        if (running!==job) return;
        stop();
        const items=job.items.filter(i=>i.answer);
        if (items.length) details({items,at:Date.now()},message);
        else show('检测结束',null,null,foot(message||'暂无检测结果。'));
    }
    async function run(items, retry=false, only=null) {
        const queue=only?[only]:items.filter(i=>!retry || (i.answer && !i.answer.ok));
        if (!queue.length) return;
        const progress=meter(0,queue.length);
        const status=el('div','probe-status');
        status.setAttribute('role','status');
        const recent=list();
        const job={items};
        show('正在检测','停止',()=>finish(job,'检测已停止，保留已完成的结果。'),
            append(el('div','probe-progress'),status,progress),recent,
            foot('关闭面板会停止检测。请保持页面在前台。'));
        running=job;
        let passed=0;
        const changed=new Set();
        for (const [index,item] of queue.entries()) {
            if (running!==job) return;
            status.textContent=(index+1)+' / '+queue.length+' · 已通过 '+passed+' 项\n'+label(item);
            const {feed,channel,source}=item;
            if (changed.has(feed.id)) {
                item.answer={error:'changed'};
                continue;
            }
            job.ticket=++serial;
            let answer;
            try {
                answer=await api('probe',{ticket:job.ticket,feed:feed.id,updated:feed.updated,channel:channel?.id,source});
            } catch {
                finish(job,'检测中断，请检查手机和电视的连接并刷新。');
                return;
            }
            if (running!==job) return;
            job.ticket=null;
            if (answer.error==='changed') changed.add(feed.id);
            item.answer=answer;
            if (answer.ok) passed++;
            progress.value=index+1;
            recent.prepend(resultRow(item));
            if (recent.children.length>5) recent.lastElementChild.remove();
        }
        finish(job,changed.size?'部分订阅已变化，已跳过相关项。请从连接管理刷新。':'');
    }
    function resultRow(item,inspect,samples) {
        const a=item.answer;
        let desc=reason(a);
        if (a.ok) desc=item.channel ? a.media+' · '+route(a) :
            a.count+(item.feed.proxy?' 个节点':' 个频道')+' · 首次响应 '+ms(a.first);
        if (item.channel) desc=item.feed.name+' · '+desc;
        else if (samples?.length) desc+=' · '+sampleStats(samples);
        const r=row(label(item),desc,inspect?()=>inspect(item):null,elapsed(a),'probe-'+category(a));
        return r;
    }
    function details(report,message='') {
        const {items,at}=report;
        const failed=items.filter(i=>!i.answer.ok).length;
        const links=items.filter(i=>!i.channel);
        const channels=items.filter(i=>i.channel);
        const samples=new Map(links.map(i=>[i.feed.id,[]]));
        for (const i of channels) samples.get(i.feed.id)?.push(i);
        const overview=[];
        if (links.length) overview.push(row('订阅解析通过','耗时包含完整下载，点按可查看首次响应。',null,
            links.filter(i=>i.answer.ok).length+' / '+links.length));
        if (channels.length) overview.push(row('媒体数据通过','按耗时从短到长排列，未确认及失败项列在末尾。',null,
            channels.filter(i=>i.answer.ok).length+' / '+channels.length));
        if (failed) overview.push(row('重测未通过项',null,()=>run(items,true),String(failed),'tint'));
        const table=el('div','probe-results');
        const sorted=channels.slice().sort((a,b)=>(a.answer.ok?a.answer.ms:Infinity)-(b.answer.ok?b.answer.ms:Infinity));
        function draw(key) {
            const filtered=key==='all'?[...links,...sorted]:items.filter(i=>!i.answer.ok);
            const rows=list();
            let limit=0;
            function more() {
                rows.querySelector('.more-results')?.remove();
                for (const item of filtered.slice(limit,limit+40)) rows.append(resultRow(item,inspect,samples.get(item.feed.id)));
                limit+=40;
                if (limit<filtered.length) rows.append(row('查看更多',null,more,null,'more-results tint'));
            }
            more();
            table.replaceChildren();
            if (failed && items.length>1) table.append(segments({all:'全部',failed:'未通过 '+failed},key,draw));
            table.append(rows);
        }
        draw('all');
        show('检测结果 · '+timeText(at),null,null,...(message?[foot(message)]:[]),list(...overview),table,
            foot(channels.length?notes:'订阅解析通过仅代表配置可读取。'),
            foot('上次订阅检测结果仅保留在当前页面，刷新页面后清除。'));
        function inspect(item) {
            const {feed,channel,answer:a}=item;
            const lines=[row('检测线路',null,null,route(a)),row('首次响应',null,null,ms(a.first))];
            if (a.ok) lines.push(row(channel?'读到媒体数据':'下载完成',null,null,ms(a.ms)));
            else lines.push(row('检测未通过',reason(a),null,ms(a.ms)));
            const actions=[row('重新检测此项',null,()=>run(items,false,item),null,'tint')];
            if (channel && channel.streams>1 && item.source==null) {
                actions.push(row('比较备用播放源',null,()=>selected([channel])));
            }
            if (a.error==='changed') {
                actions.length=0;
                actions.push(row('从电视刷新',null,()=>task(async()=>{ await read(); dismiss(); render(); },'正在刷新…'),null,'tint'));
            } else if (channel && !channel.hidden) {
                if (item.source!=null && a.ok) actions.push(row('设为首选播放源','如果当前正在播放此频道，将重新连接。',()=>
                    save('channel',{id:channel.id,source:a.source,updated:feed.updated}),null,'tint'));
                if (item.source==null) actions.push(row('在电视播放',null,()=>remote('select',channel.id),null,'tint'));
                actions.push(row('调整频道线路',null,()=>routes({id:channel.id,channel:true},channel.route)));
            } else if (!channel) actions.push(row('管理订阅',null,()=>manage(feed)));
            show(label(item),'返回',()=>details(report,message),list(...lines),list(...actions),
                foot('首次响应为收到首个请求响应头的时间。检测不会自动切换播放源。'));
        }
    }
    document.addEventListener('visibilitychange',()=>{
        if (document.hidden && running) finish(running,'页面已进入后台，检测已停止。');
    });
    return {menu,selected,summary,stop,clear:()=>reports.clear()};
})();
