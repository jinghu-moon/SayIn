"""Template sentences for two measured L1 weaknesses (docs/99 §13.9).

* Questions without a sentence-final particle. Written text ends A-not-A clauses in 。 more often than ？
  (corpus v2: 2122 vs 814; 是否 129 vs 17) because most of them are embedded. Direct questions (？) are
  generated together with embedded and 还是-declarative controls (。) so the cue is the clause, not the pattern.
* Short sentences ending in a number, in the LocalItn output format. In corpus v2, 69% of the short texts
  ending in a digit or digit + unit are KEEP (KB date phrases, truncations, commands).

Every filler is project-authored and none is taken from a gate0 error case (docs/99 §13.5). Content fillers
are split by a stable hash into a train part and a probe part, so the probe set measures generalisation to
unseen fillers; function words (subjects, times, openers, tags) are shared by both parts. Rows are kind
"template": their marks are correct by construction, so they train on gold labels without the teacher.
"""

from __future__ import annotations

import random
import zlib
from typing import Any, Callable

PARTS = ("train", "probe")
PARTICLES = "吗呢吧啊么嘛呀"

# ---------------------------------------------------------------------------
# Shared function words
# ---------------------------------------------------------------------------

SUBJ = ["你", "你们", "您", "他", "她", "他们", "我们", "咱们", "老板", "客户", "对方", "新同事"]
SUBJ_THIRD = ["", "", "他", "她", "他们", "老板", "客户", "对方", "新同事", "产品经理"]
SUBJ_FORMAL = ["", "", "您", "你们", "这边", "对方"]
WHEN = ["", "", "", "明天", "今天", "今晚", "周末", "下周", "待会儿", "现在", "下午"]
MODALS = ["会", "要", "能", "可以", "需要", "想", "应该", "打算", "愿意", "用"]
TAGS = ["是不是", "对不对", "好不好", "行不行", "可不可以", "有没有问题"]
OPENERS = ["我不知道", "我不确定", "我还没想好", "这要看", "这取决于", "我在考虑", "他问我", "你先确认一下",
           "帮我看看", "我想看看", "我得问问"]
SHIFOU_OPENERS = ["请确认", "我不确定", "还不清楚", "需要核实", "帮我查一下", "先看看"]
REGARDLESS_MAIN = ["我们都按原计划来", "都先把日志存好", "这件事都得今天做完", "我都会提前告诉你", "都要先跑一遍测试",
                   "先把草稿保存下来"]
ALT_VERBS = ["", "", "想", "打算", "准备"]

# ---------------------------------------------------------------------------
# Content fillers (split into train/probe by hash)
# ---------------------------------------------------------------------------

CONTENT: dict[str, list[str]] = {
    "vp": ["来公司", "参加周会", "重新配对", "先测试一下", "把日志发给我", "换一台电脑试试", "把这个功能删掉", "发新版本",
           "一起吃饭", "提前下班", "更新到最新版本", "重启一下路由器", "把文件传过去", "留下来加班", "开会讨论一下",
           "再等几分钟", "关掉自动发送", "帮我看一下这段代码", "改成英文界面", "订高铁票", "去医院复查", "给客户回个电话",
           "把旧版本卸载掉", "出差", "换个手机号", "带电脑过来", "调一下识别语言", "接孩子放学", "先吃点东西",
           "把截图发到群里", "改一下发送快捷键", "多买一个充电器"],
    "have": ["收到消息", "看到我发的截图", "新的报错", "别的办法", "空", "时间", "带充电器", "打开蓝牙", "登录账号",
             "备份数据", "记下那个号码", "试过重启", "听到提示音", "保存草稿", "更好的方案", "多余的数据线"],
    "shi_clause": ["网络断了", "电脑没开", "我说错了", "版本太旧了", "这里写反了", "设置没生效", "电量太低了",
                   "麦克风被占用了", "地址填错了", "权限没给", "缓存满了", "服务器挂了"],
    "shi_pred": ["忘了保存", "已经下班了", "把密码改过了", "还在开会", "记错时间了", "没收到通知", "换了新手机",
                 "不太舒服", "刚到家", "还在路上"],
    "np_adj": ["这样改|行不行|好不好|对不对", "这个价格|贵不贵|合不合适", "那家店|远不远|好不好吃", "识别结果|准不准",
               "刚才的声音|清不清楚|大不大", "这个时间|方不方便|合不合适", "新版本|稳不稳定|好不好用",
               "这件衣服|好不好看|合不合身", "网速|快不快|稳不稳定", "会议室|够不够大", "这个说法|对不对|合不合适",
               "快捷键|好不好按|顺不顺手", "房间|干不干净|热不热", "字幕|清不清楚|全不全", "预算|够不够",
               "今天的安排|满不满"],
    "vnotv": ["去不去超市", "去不去公司", "去不去图书馆", "去不去医院", "吃不吃辣的", "吃不吃早饭", "吃不吃火锅",
              "喜不喜欢这个颜色", "喜不喜欢新界面", "喜不喜欢那部电影", "知不知道这件事", "知不知道会议地址",
              "记不记得上次的方案", "记不记得停车位置", "同不同意这个方案", "同不同意改期", "认不认识新来的同事",
              "认不认识楼下的店主"],
    "alt": ["喝茶还是喝咖啡", "今天去还是明天去", "用本地识别还是用云端识别", "先改界面还是先修问题", "坐地铁还是打车",
            "发邮件还是直接打电话", "在家吃还是出去吃", "要大杯还是中杯", "走高速还是走国道", "买黑色还是白色",
            "上午开会还是下午开会", "用中文还是英文", "自己去还是叫上他们", "现在改还是发版以后改", "住酒店还是住民宿",
            "租房还是买房"],
    "shifou": ["需要重新绑定", "已经保存", "已经发布", "支持离线识别", "要先登录", "收到了回执", "可以退款", "包含运费",
               "还在保修期内", "已经备份", "能按时完成", "影响其他功能", "需要额外收费", "开启了自动发送"],
    "tag_decl": ["我们10点出发", "这个先放一放", "你已经收到了", "先把旧版本删掉", "周五之前交", "我们按这个方案来",
                 "今晚先不加班", "会议改到下午", "这个功能先隐藏", "你负责测试", "地址发到群里", "明天早点出门",
                 "先用本地识别", "图片就不发了"],
    "haishi_decl": ["我还是觉得先测试比较好", "还是按原来的方案做", "我们还是明天再说", "他最后还是同意了",
                    "我还是用本地识别", "还是你来决定", "还是先别发了", "我还是喜欢原来的界面", "最后还是没赶上高铁",
                    "还是等他回来再处理", "我们还是换个时间", "还是那个问题没解决"],
    # numbers
    "event": ["会议", "周会", "面试", "航班", "高铁", "电影", "快递", "闹钟", "直播", "体检", "家长会", "复诊", "发布会",
              "例会", "培训", "值班", "彩排", "聚餐"],
    "date_event": ["截止日期", "发版", "考试", "报名截止", "活动", "交房租", "交房", "开学", "签证面试", "年会",
                   "体检出结果", "合同到期"],
    "metric": ["电量", "进度", "识别准确率", "CPU占用", "内存占用", "成功率", "下载进度", "完成率", "出勤率", "转化率",
               "湿度", "满意度"],
    "price_item": ["这个耳机", "房租", "运费", "午饭", "打车", "会员", "这次维修", "电费", "门票", "停车费", "押金",
                   "学费", "这双鞋", "机票"],
    "quantity": ["今天走了|步|3000|25000", "延迟大概是|毫秒|20|900", "我们组一共有|个人|10|60", "这份文档有|页|10|300",
                 "大概还要|分钟|10|90", "离公司还有|米|100|2000", "视频一共|秒|15|180", "这次一共录了|条|10|500",
                 "库存还剩|件|10|999", "这个文件有|兆|10|900", "他今年|岁|18|80", "会议室能坐|个人|10|40",
                 "车速到了|公里|40|120", "已经等了|分钟|10|60", "排队排到了|号|10|300", "报名的已经有|个人|10|500"],
    "decimal": ["体温是|度|360|399|10", "今天跑了|公里|15|211|10", "汇率是||600|750|100", "评分是|分|30|50|10",
                "身高是|米|150|195|100", "油价是|元|650|899|100"],
    "code": ["验证码是|6", "房间号是|4", "我的工号是|5", "快递单号是|10", "会议号是|9", "车牌尾号是|4", "取件码是|6",
             "座位号是|2", "手机尾号是|4", "订单编号是|8", "分机号是|4", "门禁密码是|6"],
    "version": ["我现在用的是Android |int", "手机升级到了Android |int", "项目的Python版本是|ver2", "这个包的版本是|ver3",
                "电脑装的是Windows |int", "项目的Kotlin已经更新到|ver2", "最新版本是|ver3", "固件版本号是|ver3"],
}
TIME_VERBS = ["改到", "定在", "是", "约在", "推迟到", "提前到", "安排在"]
DATE_VERBS = ["是", "定在", "改到", "在"]
METRIC_VERBS = ["还剩", "到了", "提高了", "降到了", "只有", "大概是", "已经到了"]
PRICE_VERBS = ["是", "要", "花了", "才", "一共", "大概", "总共花了"]


def filler_part(value: str) -> str:
    return "probe" if zlib.crc32(value.encode("utf-8")) % 4 == 0 else "train"


class Slots:
    def __init__(self, rng: random.Random, part: str) -> None:
        if part not in PARTS:
            raise ValueError(part)
        self.rng = rng
        self.content = {k: [v for v in vs if filler_part(v) == part] for k, vs in CONTENT.items()}

    def __call__(self, name: str) -> str:
        return self.rng.choice(self.content[name])

    def pick(self, values: list[str]) -> str:
        return self.rng.choice(values)


def _anot(modal: str) -> str:
    return f"{modal[0]}不{modal}"


# ---------------------------------------------------------------------------
# Questions: (family, clause without final mark, mark)
# ---------------------------------------------------------------------------

def _question_core(s: Slots, when: str = "") -> tuple[bool, str]:
    """A question clause without a particle, used directly (？) or embedded (。); True if it takes a subject.
    `when` only precedes eventive predicates (不 *他待会儿喜不喜欢)."""
    r = s.rng.random()
    if r < 0.30:
        return True, f"{when}{_anot(s.pick(MODALS))}{s('vp')}"
    if r < 0.45:
        return True, f"{when}有没有{s('have')}"
    if r < 0.60:
        np_, *adjs = s("np_adj").split("|")
        return False, f"{np_}{s.pick(adjs)}"
    if r < 0.75:
        return True, s("vnotv")
    return True, f"{s.pick(ALT_VERBS)}{s('alt')}"


def _direct(s: Slots) -> tuple[str, str]:
    r = s.rng.random()
    if r < 0.55:
        subject, core = _question_core(s, s.pick(WHEN))
        return "direct", f"{s.pick(SUBJ)}{core}" if subject else core
    if r < 0.65:
        return "shibushi", f"是不是{s('shi_clause')}"
    if r < 0.75:
        return "shibushi", f"{s.pick(SUBJ)}是不是{s('shi_pred')}"
    if r < 0.87:
        return "shifou", f"{s.pick(SUBJ_FORMAL)}是否{s('shifou')}"
    return "tag", f"{s('tag_decl')}，{s.pick(TAGS)}"


def _embedded(s: Slots) -> tuple[str, str]:
    r = s.rng.random()
    if r < 0.55:
        subject, core = _question_core(s)
        return "embedded", f"{s.pick(OPENERS)}{s.pick(SUBJ_THIRD) if subject else ''}{core}"
    if r < 0.70:
        return "embedded", f"{s.pick(SHIFOU_OPENERS)}是否{s('shifou')}"
    if r < 0.85:
        head = f"{_anot(s.pick(MODALS))}{s('vp')}" if s.rng.random() < 0.6 else f"是否{s('shifou')}"
        return "regardless", f"{s.pick(['不管', '无论'])}{s.pick(SUBJ_THIRD)}{head}，{s.pick(REGARDLESS_MAIN)}"
    return "haishi", s("haishi_decl")


def question_sentence(s: Slots) -> tuple[str, str]:
    """One sentence with its final mark: direct questions end ？, embedded/declarative controls end 。."""
    if s.rng.random() < 0.55:
        family, clause = _direct(s)
        return family, clause + "？"
    family, clause = _embedded(s)
    return family, clause + "。"


# ---------------------------------------------------------------------------
# Numbers (LocalItn output format)
# ---------------------------------------------------------------------------

def _clock(rng: random.Random) -> str:
    prefix, lo, hi = rng.choice([("早上", 6, 9), ("上午", 8, 11), ("中午", 12, 12), ("下午", 1, 6), ("晚上", 6, 11),
                                 ("", 1, 12)])
    minute = rng.choice(["", "", "半", "半", *(f"{m}分" for m in (10, 15, 20, 25, 40, 45, 50))])
    return f"{prefix}{rng.randint(lo, hi)}点{minute}"


def _date(rng: random.Random) -> str:
    md = f"{rng.randint(1, 12)}月{rng.randint(1, 28)}{rng.choice(['号', '号', '日'])}"
    return f"{rng.randint(2025, 2027)}年{md}" if rng.random() < 0.2 else md


def _percent(rng: random.Random) -> str:
    return f"{rng.randint(1, 99)}%" if rng.random() < 0.7 else f"{rng.randint(10, 999) / 10:g}%"


def _number_clause(s: Slots) -> tuple[str, str]:
    rng = s.rng
    r = rng.random()
    if r < 0.20:
        return "time", f"{s('event')}{s.pick(TIME_VERBS)}{_clock(rng)}"
    if r < 0.32:
        return "date", f"{s('date_event')}{s.pick(DATE_VERBS)}{_date(rng)}"
    if r < 0.46:
        return "percent", f"{s('metric')}{s.pick(METRIC_VERBS)}{_percent(rng)}"
    if r < 0.60:
        amount = rng.randint(10, 9999) if rng.random() < 0.85 else f"{rng.randint(100, 9999) / 10:g}"
        return "money", f"{s('price_item')}{s.pick(PRICE_VERBS)}{amount}{rng.choice(['元', '块', '块钱'])}"
    if r < 0.76:
        head, unit, lo, hi = s("quantity").split("|")
        return "quantity", f"{head}{rng.randint(int(lo), int(hi))}{unit}"
    if r < 0.82:
        head, unit, lo, hi, scale = s("decimal").split("|")
        number = f"{rng.randint(int(lo), int(hi)) / int(scale):.{len(scale) - 1}f}"
        return "quantity", f"{head}{number}{unit}"
    if r < 0.94:
        head, digits = s("code").split("|")
        n = int(digits)
        return "code", head + "".join(str(rng.randint(0, 9)) for _ in range(n))
    head, form = s("version").split("|")
    version = {"int": str(rng.randint(10, 16)), "ver2": f"{rng.randint(1, 3)}.{rng.randint(0, 14)}",
               "ver3": f"{rng.randint(0, 5)}.{rng.randint(0, 20)}.{rng.randint(0, 30)}"}[form]
    return "version", head + version


def number_sentence(s: Slots) -> tuple[str, str]:
    """A short statement ending in a number (。), a few comma-joined pairs, and some questions ending in a number."""
    rng = s.rng
    r = rng.random()
    if r < 0.08:
        a, b = sorted(rng.sample(range(1, 12), 2))
        return "question", f"{s('event')}是{a}点还是{b}点？"
    if r < 0.14:
        return "question", f"{s('metric')}是不是只有{_percent(rng)}？"
    family, clause = _number_clause(s)
    if r < 0.30:
        clause = f"{clause}，{_number_clause(s)[1]}"
    return family, clause + "。"


# ---------------------------------------------------------------------------
# Rows
# ---------------------------------------------------------------------------

GENERATORS: dict[str, Callable[[Slots], tuple[str, str]]] = {"question": question_sentence, "number": number_sentence}


def targeted_text(s: Slots, what: str, pair_ratio: float = 0.3) -> tuple[str, str]:
    """One or two sentences of the family, so sentence-internal ？/。 also occur."""
    family, text = GENERATORS[what](s)
    if s.rng.random() < pair_ratio:
        text += GENERATORS[what](s)[1]
    return family, text


def targeted_samples(rng: random.Random, what: str, n: int, part: str = "train") -> list[dict[str, Any]]:
    s = Slots(rng, part)
    rows = []
    for k in range(n):
        family, text = targeted_text(s, what)
        rows.append({"group": f"t{what[0]}:{k}", "source": f"template:{what}:{family}", "license": "generated",
                     "kind": "template", "text": text})
    return rows


def probe_rows(what: str, n: int, seed: int = 99) -> list[dict[str, Any]]:
    """gate0-format probe rows from the probe fillers: the input keeps internal marks and drops the final one."""
    s = Slots(random.Random(seed), "probe")
    rows, seen = [], set()
    while len(rows) < n:
        family, text = GENERATORS[what](s)
        if text in seen:
            continue
        seen.add(text)
        rows.append({"id": f"probe-{what}-{len(rows):04d}", "group": f"{what}:{family}", "input": text[:-1],
                     "references": [text], "source": f"template:{what}:{family}"})
    return rows
