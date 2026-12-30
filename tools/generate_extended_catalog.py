from pathlib import Path
import json, re, urllib.request, urllib.parse, concurrent.futures as cf, sys

ROOT=Path('/home/user/tvpilot-src/app/src/main/assets')
ir=json.loads((ROOT/'ir_profiles.json').read_text())
rc=json.loads((ROOT/'recipes.json').read_text())
curated_ids={b['id'] for b in rc['brands']}
curated_names={b['name'].split('/')[0].strip().lower() for b in rc['brands']}

all_files=open('/home/user/flipper_files.txt').read().splitlines()
ir_files=[p for p in all_files if p.endswith('.ir')]

# Curated existing brand keyword names (Chinese and English) to avoid duplicates
extra_exclude_dir={'Hotels','Telecontrole','Bose'} # non-TV / pure soundbar / controller buckets
curated_dirs={'xiaomi','tcl','ffalcon','hisense','konka','sony','philips','toshiba','sharp','haier','generic'}

# Known Chinese / market brands lacking dedicated Flipper folders -> still get manual route cards (honest no-code state)
manual_only=[
    ('skyworth','创维 Skyworth','SKW','国内','Android 智能电视常见品牌；Flipper 公开库未收录稳定专用码，支持导入 .ir 或实体遥控走手动路线。','#D9232E','SKYWORTH'),
    ('coocaa','酷开 Coocaa','COO','国内','创维旗下酷开系统电视；部分机型需进入本机信息或工厂菜单，优先走手动路线并核对屏幕。','#F04438','COOCAA'),
    ('changhong_manual','长虹 Changhong','CH','国内','含长虹 CHiQ 机型；不同代际菜单差异较大，若列表中已有内置码组可自动优先选用。','#D92525','CHANGHONG'),
    ('letv','乐视超级电视 LeTV','乐','国内','EUI / 安卓定制系统；新款封闭固件可能隐藏开发者入口。','#E02B20','LETV'),
    ('pptv','PPTV 智能电视','PP','国内','PPTV 安卓电视盒子与一体机通用路线。','#2468F2','PPTV'),
    ('whaley','微鲸 Whaley','微','国内','微鲸智能电视（基于 Android 深度定制），可在设置/关于中查找版本号。','#13B5B1','WHALEY'),
    ('stormtv','暴风 TV','暴','国内','暴风超体电视等安卓定制机型；部分老系统需在系统设置里找开发者入口。','#E53935','STORM'),
    ('lenovo_tv','联想智能电视 Lenovo','LEN','国内','联想 Android TV / 定制安卓机型通用路线。','#1976D2','LENOVO'),
    ('leader_tv','统帅 Leader（海尔旗下）','统','国内','海尔旗下统帅电视，部分与海尔/模卡平台共用路线，可同时试「海尔 / 模卡」卡片码组。','#00897B','LEADER'),
    ('casarte_tv','卡萨帝电视 Casarte','卡','国内','海尔高端品牌，安卓型号可尝试开发者版本号路线或参考海尔卡片。','#5E35B1','CASARTE'),
    ('oneplus_tv','一加电视 OnePlus TV','1+','海外','一加 Q1/U/Y 等系列多为 Android TV / Google TV，原生版本号路线适配度高。','#EB0028','ONEPLUS'),
    ('realme_tv','真我电视 realme TV','RM','海外','基于 Android TV 定制，原生版本号路线适配度高。','#FFC915','REALME'),
    ('nokia_tv','诺基亚电视 Nokia TV','NOK','海外','海外授权 Android TV 机型通用路线。','#124191','NOKIA'),
    ('motorola_tv','摩托罗拉电视 Motorola','MOT','海外','海外市场安卓智能电视通用路线。','#1565C0','MOTOROLA'),
    ('huawei_tv','华为智慧屏 Huawei','HW','国内','注意：鸿蒙 HarmonyOS 智慧屏没有标准安卓 ADB；早期部分安卓底层型号可尝试开发者选项路线。','#C7000B','HUAWEI'),
    ('honor_tv','荣耀智慧屏 Honor','HN','国内','早期安卓底层荣耀电视可尝试开发者选项；鸿蒙版本不支持标准 Android ADB。','#3D5AFE','HONOR'),
    ('oppo_tv','OPPO 智能电视','OP','国内','OPPO 智能电视基于安卓定制，可在系统设置关于页尝试版本号路线。','#2E8B57','OPPO'),
    ('vidda_extra','Vidda 独立入口（同海信码库）','VD','国内','Vidda 为海信旗下品牌，已关联海信码组可直接试配。','#0288D1','VIDDA'),
    ('kktv_extra','KKTV 独立入口（同康佳官方码）','KK','国内','KKTV 为康佳旗下互联网品牌，直接绑定康佳官方遥控码组。','#F4511E','KKTV'),
    ('redmi_extra','Redmi 红米电视独立入口','RD','国内','Redmi 与小米生态链遥控器协议通用，直接绑定小米原始采样码组。','#FF5722','REDMI'),
]
# Share codes for related sub-brands
code_alias={'vidda_extra':['hisense_9','hisense_10','hisense_11','hisense_12'],'kktv_extra':['konka_13'],'redmi_extra':['xiaomi_1'],'leader_tv':[],'casarte_tv':[]}

# Collect candidate files per brand folder from TVs/<Dir>
tv_dirs={}
for p in ir_files:
    parts=p.split('/')
    if len(parts)==3 and parts[0]=='TVs' and parts[1] not in extra_exclude_dir:
        tv_dirs.setdefault(parts[1],[]).append(p)

# Extra brands from IR_Plus allowlist that are not covered by TV dirs
irp_dirs={}
for p in ir_files:
    s=p.split('/')
    if len(s)>=5 and s[0]=='_Converted_' and s[1]=='IR_Plus' and len(s[2])==1:
        irp_dirs.setdefault(s[3],[]).append(p)

extra_irp_allow=['AOC','ACER','BENQ','CHANGHONG','HUAWEI','MOTOROLA','HUMAX','TECHNISAT','EDISION','OPTICUM','AMIKO','AIWA','SANSUI','MITSUBISHI','PHILCO','CROMA','OPPO','SKY','CISCO','TECHNICOLOR','SAGEM','UFO','NOKIA','REALME','ONEPLUS','VU','HYUNDAI','HITACHI','SANYO','MEDION','STRONG','GRUNDIG','AKAI','SANYO']
# Only those with files and not already represented in tv_dirs (case-insensitive)
tv_dir_upper={d.upper():d for d in tv_dirs}

# Slug and clean names
slug_map={}
def slug(s):
    x=re.sub(r'[^a-z0-9]+','_',s.lower()).strip('_')
    if not x or x[0].isdigit(): x='b_'+x
    if x in curated_ids or x in slug_map: x='tv_'+x
    slug_map[x]=True
    return x

non_android={'samsung':('三星 Samsung（Tizen 为主）','三星主流电视使用 Tizen 系统，不支持标准 Android ADB；仅部分外销特殊安卓/电视盒子型号适用本页路线。'),
             'lg':('LG（webOS 为主）','LG 主流电视为 webOS，开发者模式不是标准 ADB，不能按安卓路线开启；请确认是外接 Android 盒子/特殊型号再试。'),
             'roku':('Roku 流媒体 / Roku 电视','Roku OS 不支持标准 Android ADB，本页仅对明确使用安卓系统的代工盒子型号有参考意义。')}

curated_match_dirs={'xiaomi':'xiaomi','tcl':'tcl','ffalcon':'ffalcon','hisense':'hisense','konka':'konka','sony':'sony','philips':'philips','toshiba':'toshiba','sharp':'sharp','haier':'haier'}

work=[] # (bid, display_name, dir_label, category, paths, notice, accent, is_manual_only)
accents=['#1E88E5','#8E24AA','#00897B','#F4511E','#3949AB','#00ACC1','#5E35B1','#C0CA33','#6D4C41','#546E7A']
ci=0

# Special mapping to curated profile groups for related cards
direct_codes={
    'vidda_extra':['hisense_9','hisense_10','hisense_11'],
    'kktv_extra':['konka_13'],
    'redmi_extra':['xiaomi_1'],
}

# Pre-download candidates for extended dirs
jobs={} # path -> brand folder tag
for d in sorted(tv_dirs):
    du=d.upper()
    if d in curated_match_dirs or du in ('TCL','HISENSE','XIAOMI','PHILIPS','SONY','SHARP','TOSHIBA','HAIER','SAMSUNG_DUMMY') and du in ('XIAOMI','TCL','HISENSE','SONY','PHILIPS','TOSHIBA','SHARP','HAIER','KONKA'):
        continue
    fs=tv_dirs[d]
    fs_sorted=sorted(fs, key=lambda p:(0 if re.search(r'smart|tv|android|google',p.lower()) else 1, len(p)))
    for p in fs_sorted[:4]: jobs[p]=('tvdir',d)

for name in extra_irp_allow:
    if name not in irp_dirs or name in tv_dir_upper: continue
    # skip audio/pure AV brands from allowlist mistakes
    if name in ('YAMAHA','ONKYO','DENON'): continue
    for p in sorted(irp_dirs[name])[:3]:
        jobs[p]=('irp',name)

print('candidate files to download:',len(jobs))
raw_root=Path('/home/user/brand_ir_cache'); raw_root.mkdir(exist_ok=True)
def fetch(p):
    out=raw_root/(re.sub(r'[^A-Za-z0-9_.-]','_',p))
    if out.exists(): return p, out.read_text(errors='ignore')
    url='https://raw.githubusercontent.com/Lucaslhm/Flipper-IRDB/main/'+urllib.parse.quote(p)
    for _ in range(3):
        try:
            b=urllib.request.urlopen(url,timeout=30).read()
            out.write_bytes(b)
            return p,b.decode('utf-8',errors='ignore')
        except Exception:
            pass
    return p,None

texts={}
with cf.ThreadPoolExecutor(max_workers=14) as ex:
    for p,t in ex.map(fetch, list(jobs.keys())):
        if t: texts[p]=t
print('downloaded texts',len(texts))

# Reuse encoder functions without executing script bottom
src=open('/home/user/gen_ir_core_clean.py').read()
ns={}
exec(src, ns)
ns['read_git'] = lambda path: texts.get(path, '')

# Improved raw cleaner matching runtime algorithm
def clean_raw2(nums):
    nums=[int(x) for x in nums]
    while len(nums)>2 and nums[0]>50000: nums=nums[1:]
    if len(nums)<40: return [max(20,int(round(x/10.0)*10)) for x in nums[:max(2,len(nums)//2*2)]]
    pref=nums[:12]; bestI=-1; bestGap=-1
    for i in range(24,min(len(nums)-12,700)+1,2):
        gap=nums[i-1]
        if gap>=1500:
            err=sum(abs(nums[i+k]-pref[k])/max(1,pref[k]) for k in range(12))/12.0
            if err<0.18 and gap>bestGap and sum(nums[:i])>6000:
                bestI=i; bestGap=gap
    if bestI>0: cut=bestI-1
    else:
        acc=0; count=0
        for idx,v in enumerate(nums):
            if idx>=40 and idx%2==1 and v>25000: break
            acc+=v
            if acc>140000: break
            count+=1
        cut=min(120, count if count%2==1 else max(2,count-1))
    out=[max(20,int(round(x/10.0)*10)) for x in nums[:cut]]
    return out

# Patch ns clean_raw used by enc_entry
ns['clean_raw']=clean_raw2

priority=['UP','DOWN','LEFT','RIGHT','OK','BACK','HOME','MENU','SETTINGS','SOURCE','EXIT','MUTE','VOL_UP','VOL_DOWN','CH_UP','CH_DOWN','DIGIT_0','DIGIT_1','DIGIT_2','DIGIT_3']

profiles_all=list(ir)
existing_ids={p['id'] for p in profiles_all}
brands_out=list(rc['brands'])
used_names_lower={b['name'].split('/')[0].strip().lower() for b in brands_out}

def make_routes(bid,name,platform_warn=False):
    warn='' if not platform_warn else '注意：该品牌多数机型不是标准安卓系统，只有确认电视运行 Android TV / Google TV 时才执行以下步骤。'
    return [{
        'id':f'{bid}_std','title':'原生 Android TV 标准路线（内部版本号连按）','subtitle':('适合确认使用 Android TV / Google TV 的机型' if not platform_warn else '仅限明确是安卓系统的型号（非 Tizen/webOS/Roku）'),
        'riskLevel':'SAFE','needConsent':False,
        'riskNotice':warn or '不同固件菜单翻译可能为「内部版本号 / 版本号 / Build」，不要点「Android 版本」。',
        'steps':[
            {'title':'用遥控器进入系统设置','detail':'优先按原配遥控器「设置」键（或主页右上角齿轮）。有「设备偏好设置」也可直接进。','expected':'弹出电视设置菜单或侧边设置面板','mode':'MANUAL','keys':[],'delayMs':360,'action':'OPEN_REMOTE'},
            {'title':'对准「内部版本号 / Build」连按 OK 7 次','detail':'先用方向键把高亮光标停在「内部版本号（Build number）」一栏上（不是 Android 版本），确认无误后点下方「发送本段」；无匹配码组请用原配遥控按 OK。','expected':'底部弹出「再按 X 次即可开启开发者模式」或「您已处于开发者模式」','mode':'AUTO_KEYS','keys':['OK']*7,'delayMs':350,'action':''},
            {'title':'打开开发者选项里的 ADB / 网络调试','detail':'返回设置主菜单找到「系统 / 设备偏好设置 → 开发者选项」，打开「USB 调试 / ADB 调试」以及「网络调试 / 无线调试」（若有）。','expected':'开发者选项菜单出现并提示开启 USB 调试风险','mode':'MANUAL','keys':[],'delayMs':360,'action':'OPEN_REMOTE'},
            {'title':'确认电视 IP 并去连接','detail':'进入 设置 → 网络与互联网 → 状态（或关于 → 状态）查看电视 IPv4 地址，与手机连同一个 WiFi。','expected':'看到形如 192.168.x.x 的电视 IP 地址','mode':'MANUAL','keys':[],'delayMs':360,'action':'GO_CONNECT'}
        ]
    }]

added_brands=0; added_profiles=0
# Iterate tv_dirs excluding curated
for d in sorted(tv_dirs):
    if d in ('Xiaomi','TCL','Ffalcon','Hisense','Sony','Philips','Toshiba','Sharp','Haier'): continue
    if d in extra_exclude_dir: continue
    bid=slug(d)
    label_dir=d
    notice='红外码来自 Flipper-IRDB 公开采样，同品牌不同年代/地区遥控器可能不同，先用安全试键验证方向与 OK 是否有效。'
    name=label_dir
    plat_warn=False
    if d.lower() in non_android:
        name,notice=non_android[d.lower()]; plat_warn=True
    elif label_dir.lower() in ('android',):
        name='通用 Android TV / 安卓电视盒子'; notice='杂牌安卓电视棒、外贸盒子（TV Box）常用通用安卓红外码，可在下方多组之间测试。'
    category='海外'
    # Handle known category for Chinese-ish labels in TVs list
    if label_dir in ('BBK','Haier'): category='国内'

    profs_for=[]
    for p in tv_dirs[d]:
        if p not in texts or len(profs_for)>=2: continue
        try:
            prof=ns['make_profile'](f'{bid}_auto_{len(profs_for)+1}',f'{name} 候选遥控 {len(profs_for)+1}（{Path(p).stem[:22]}）',p)
        except Exception:
            continue
        keys={b['key'] for b in prof['buttons']}
        if not ({'UP','DOWN','OK'} <= keys or {'OK','LEFT','RIGHT'} <= keys or {'UP','OK','BACK'} <= keys): continue
        # Deduplicate same signature across candidates for this brand
        sig=tuple(sorted((b['key'],b['frequency'],tuple(b['pattern'])) for b in prof['buttons']))
        if any(tuple(sorted((b['key'],b['frequency'],tuple(b['pattern'])) for b in q['buttons']))==sig for q in profs_for): continue
        trimmed=[b for k in priority for b in prof['buttons'] if b['key']==k]
        prof['brandId']=bid
        prof['buttons']=trimmed
        prof['note']='同品牌跨型号通用性有限；若方向无反应请换下一组码或导入 .ir。'
        prof['source']='Flipper-IRDB (CC0)'
        profs_for.append(prof)

    if not profs_for: continue
    pid_list=[p['id'] for p in profs_for]
    profiles_all.extend(profs_for)
    added_profiles+=len(profs_for)
    brands_out.append({
        'id':bid,'name':name,'short':label_dir[:3].upper(),'subtitle':f'{len(profs_for)} 组候选红外码 · ' + ('非标准安卓 TV 系统提示' if plat_warn else '安卓开启路线 / 可导码'),
        'category':category,'accent':accents[ci%len(accents)],'notice':notice,
        'tags':[d,label_dir],'profiles':pid_list,'routes':make_routes(bid,name,plat_warn)
    })
    ci+=1; added_brands+=1

# Extra IRP-only allowlist brands with valid codes
for name in extra_irp_allow:
    if name not in texts: pass
    # Only if we didn't already add from tv_dirs and brand exists
    if any(b['name'].upper().startswith(name) and b['id'].startswith(name.lower()) for b in brands_out): continue
    if name in ('MEDION','STRONG','GRUNDIG','AKAI','HITACHI','SANYO','OPPO','HUAWEI'): continue # either already TV dir or manual card
    if not any(p.startswith(f'_Converted_/IR_Plus/') and f'/{name}/' in p for p in jobs): continue
    bid=slug(name.lower()+'_tv')
    if name.upper() in ('SANSUI',) and any('Sansui' in b['name'] for b in brands_out): continue
    if name.upper() in ('AIWA',) and any('Aiwa' in b['name'] or b['short']=='AWA' for b in brands_out): continue
    profs_for=[]
    candidates=[p for p in jobs if jobs[p][1]==name and p in texts]
    for p in candidates:
        if len(profs_for)>=1: break
        try: prof=ns['make_profile'](f'{bid}_auto_1',f'{name} 候选码组（{Path(p).stem[:20]}）',p)
        except Exception: continue
        keys={b['key'] for b in prof['buttons']}
        if 'OK' not in keys: continue
        prof['brandId']=bid
        prof['buttons']=[b for k in priority for b in prof['buttons'] if b['key']==k]
        prof['source']='Flipper-IRDB (CC0)'
        prof['note']='候选红外码；未收录的机型可导入 .ir 或手造 NEC。'
        profs_for.append(prof)
    if not profs_for: continue
    plat_warn = name in ('SKY',)
    profiles_all.extend(profs_for); added_profiles+=len(profs_for)
    brands_out.append({
        'id':bid,'name':name,'short':name[:3],'subtitle':f'{len(profs_for)} 组候选红外码 · 安卓/盒子路线',
        'category':'海外','accent':accents[ci%len(accents)],'notice':'来自转换红外围库候选机型，请先用安全试键验证方向与 OK。'+('SKY 卫星机顶盒多为 Linux 封闭系统，非标准 ADB。' if plat_warn else ''),
        'tags':[name],'profiles':[p['id'] for p in profs_for],'routes':make_routes(bid,name,plat_warn)
    })
    ci+=1; added_brands+=1

# Add manual-only / alias brands (include shared codes for sub-brands)
prof_by_id={p['id']:p for p in profiles_all}
for bid,name,short,cat,notice,accent,tag in manual_only:
    if bid in curated_ids: continue
    # If already in brands_out from TV dirs (e.g. Changhong? not in TV dirs; Huawei skipped TV dirs? Huawei not in TVs) check tag
    existing=next((b for b in brands_out if tag.lower() in b['name'].lower() and bid in ('vidda_extra','kktv_extra','redmi_extra')),None)
    ids=[]
    for cid in direct_codes.get(bid,[]):
        if cid in prof_by_id:
            clone=dict(prof_by_id[cid]); clone['id']=f'{bid}_{cid}'; clone['brandId']=bid
            clone['label']=f'{name.split("（")[0]} · 关联码组（{prof_by_id[cid]["label"][:16]}）'
            clone['source']=prof_by_id[cid]['source']; clone['note']=prof_by_id[cid].get('note','')+'（关联品牌共用码）'
            profiles_all.append(clone); ids.append(clone['id']); added_profiles+=1
    brands_out.append({
        'id':bid,'name':name,'short':short,'subtitle':('关联同集团码组 · 可直接试配' if ids else '手动开启路线 · 可导入红外码/手造 NEC'),
        'category':cat,'accent':accent,'notice':notice,'tags':[tag],'profiles':ids,
        'routes':make_routes(bid,name,platform_warn=('智慧屏' in name or 'Roku' in name))
    })

# Verify all patterns globally: positive ints, duration < 1.85s, length reasonable
clean_profiles=[]
for p in profiles_all:
    fixed=[]
    for b in p['buttons']:
        pat=[int(x) for x in b['pattern']]
        tot=sum(pat)
        if len(pat)<2 or len(pat)>400 or tot>1850000 or any(x<=0 or x>200000 for x in pat):
            continue
        fixed.append({'key':b['key'],'frequency':max(20000,min(80000,int(b['frequency']))),'pattern':pat})
    if fixed:
        p['buttons']=fixed; clean_profiles.append(p)

(ROOT/'ir_profiles.json').write_text(json.dumps(clean_profiles,ensure_ascii=False,separators=(',',':')),encoding='utf-8')
rc['brands']=brands_out
(ROOT/'recipes.json').write_text(json.dumps(rc,ensure_ascii=False,separators=(',',':')),encoding='utf-8')
print('RESULT brands total =',len(brands_out),'(+manual only zero-code cards included), profiles total =',len(clean_profiles),'assets bytes=',(ROOT/'ir_profiles.json').stat().st_size, (ROOT/'recipes.json').stat().st_size)
print('sample brands:',[b['name'] for b in brands_out[:45]])