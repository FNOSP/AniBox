//! XPath 子集解析/求值引擎与轻量 JSONPath 提取工具。

use serde_json::Value;
use std::collections::HashSet;

// ───────────────────────── XPath 子集引擎 ─────────────────────────

#[derive(Debug, Clone)]
pub(super) enum Pred {
    Pos(usize),
    Eq(String, String),
    Contains(String, String),
    StartsWith(String, String),
}

#[derive(Debug, Clone)]
pub(super) enum Test {
    Tag(String),
    Any,
    Attr(String),
    Text,
}

/// XPath 轴（子集）：`//`=Descendant（经 descendant-or-self::node() 展开）、
/// `/`=Child、`self::`、`following-sibling::`（ezdmw 的选集规则用到后两个）。
#[derive(Debug, Clone, Copy, PartialEq)]
pub(super) enum Axis {
    Child,
    Desc,
    SelfAxis,
    FollowingSibling,
}

#[derive(Debug, Clone)]
pub(super) struct Step {
    pub(super) axis: Axis,
    pub(super) test: Test,
    pub(super) preds: Vec<Pred>,
}

pub(super) fn unquote(s: &str) -> String {
    let t = s.trim();
    if t.len() >= 2
        && ((t.starts_with('\'') && t.ends_with('\'')) || (t.starts_with('"') && t.ends_with('"')))
    {
        t[1..t.len() - 1].to_string()
    } else {
        t.to_string()
    }
}

pub(super) fn parse_pred(raw: &str) -> Result<Pred, String> {
    let p = raw.trim();
    if p.is_empty() {
        return Err("空谓词".into());
    }
    if p.chars().all(|c| c.is_ascii_digit()) {
        return Ok(Pred::Pos(p.parse().map_err(|_| "谓词下标解析失败")?));
    }
    if let Some(rest) = p.strip_prefix("starts-with(") {
        let inner = rest.strip_suffix(')').ok_or("starts-with() 缺右括号")?;
        let (left, right) = inner
            .split_once(',')
            .ok_or("starts-with() 需要 @attr 与字符串两个参数")?;
        let attr = left
            .trim()
            .strip_prefix('@')
            .ok_or("starts-with() 第一个参数必须是 @attr")?
            .trim()
            .to_string();
        return Ok(Pred::StartsWith(attr, unquote(right)));
    }
    if let Some(rest) = p.strip_prefix("contains(") {
        let inner = rest.strip_suffix(')').ok_or("contains() 缺右括号")?;
        let (left, right) = inner
            .split_once(',')
            .ok_or("contains() 需要 @attr 与字符串两个参数")?;
        let attr = left
            .trim()
            .strip_prefix('@')
            .ok_or("contains() 第一个参数必须是 @attr")?
            .trim()
            .to_string();
        return Ok(Pred::Contains(attr, unquote(right)));
    }
    if let Some((left, right)) = p.split_once('=') {
        let attr = left
            .trim()
            .strip_prefix('@')
            .ok_or("等值谓词左边必须是 @attr")?
            .trim()
            .to_string();
        return Ok(Pred::Eq(attr, unquote(right)));
    }
    Err(format!("不支持的谓词: {p}"))
}

pub(super) fn parse_step(raw: &str, default_axis: Axis) -> Result<Step, String> {
    let raw = raw.trim();
    if raw.is_empty() {
        return Err("空 XPath 步进".into());
    }
    // 显式轴前缀（ezdmw 的选集规则用 self:: / following-sibling::）
    let (axis, raw) = if let Some(rest) = raw.strip_prefix("self::") {
        (Axis::SelfAxis, rest.trim())
    } else if let Some(rest) = raw.strip_prefix("following-sibling::") {
        (Axis::FollowingSibling, rest.trim())
    } else if raw == ".." || raw.starts_with("../") {
        // [lc-1624] 父节点轴：社区规则里没有，但写成 `..` 时给**可诊断**错误，
        // 而不是被当成一个名为 ".." 的标签静默匹配不到（表现为"没结果"，更难查）。
        return Err("暂不支持父节点轴 `..`（如需请改写为绝对路径）".into());
    } else if let Some(name) = [
        "parent::",
        "ancestor::",
        "ancestor-or-self::",
        "preceding-sibling::",
        "preceding::",
        "descendant::",
        "descendant-or-self::",
        "child::",
        "attribute::",
    ]
    .iter()
    .find_map(|a| raw.strip_prefix(*a))
    {
        return Err(format!(
            "暂不支持的轴 `{}`（仅支持 //、/、self::、following-sibling::）",
            &raw[..raw.len() - name.len()]
        ));
    } else {
        (default_axis, raw)
    };
    if let Some(attr) = raw.strip_prefix('@') {
        let name = attr.trim();
        // [lc-1624] `@attr` 混写谓词/路径（如 @href[1]、@href/a）不是合法属性步进，
        // 原实现会把整串当成属性名 → 静默匹配不到。这里给可诊断错误。
        if name.is_empty() || name.contains('[') || name.contains('/') {
            return Err(format!(
                "属性步进写法不支持: @{name}（属性名里不应含 [ 或 /）"
            ));
        }
        return Ok(Step {
            axis,
            test: Test::Attr(name.to_string()),
            preds: Vec::new(),
        });
    }
    if raw == "text()" {
        return Ok(Step {
            axis,
            test: Test::Text,
            preds: Vec::new(),
        });
    }
    let (tag, rest) = match raw.find('[') {
        Some(p) => (&raw[..p], &raw[p..]),
        None => (raw, ""),
    };
    let test = if tag.trim() == "*" {
        Test::Any
    } else {
        Test::Tag(tag.trim().to_string())
    };
    // 逐个抠 [ ... ]（谓词内可含引号）
    let mut preds = Vec::new();
    let mut rest = rest;
    while let Some(st) = rest.find('[') {
        let mut depth = 0usize;
        let mut q: Option<char> = None;
        let mut end = st;
        for (i, c) in rest[st..].char_indices() {
            if let Some(qc) = q {
                if c == qc {
                    q = None;
                }
            } else {
                match c {
                    '\'' | '"' => q = Some(c),
                    '[' => depth += 1,
                    ']' => {
                        depth -= 1;
                        if depth == 0 {
                            end = st + i;
                            break;
                        }
                    }
                    _ => {}
                }
            }
        }
        if q.is_some() || depth != 0 {
            return Err(format!("谓词括号不闭合: {raw}"));
        }
        preds.push(parse_pred(&rest[st + 1..end])?);
        rest = &rest[end + 1..];
    }
    Ok(Step { axis, test, preds })
}

/// 解析整条 XPath 为**联合分支**：顶层 `|`（引号/括号外）把表达式切成多条
/// 供选路径（ezdmw chapterResult 用 4 个分支取不同线路的选集链接）。
/// 每条分支内部按 `.` 开头 = 相对上下文求值。
///
/// [lc-1624] 空分支（如末尾多写 `|`）直接忽略 —— "能解析就解析"；只有整条都没有
/// 可解析分支时才报错。
pub(super) fn parse_xpath(expr: &str) -> Result<Vec<Vec<Step>>, String> {
    let mut branches: Vec<String> = Vec::new();
    let mut depth = 0i32;
    let mut q: Option<char> = None;
    let mut start = 0usize;
    for (i, c) in expr.char_indices() {
        if let Some(qc) = q {
            if c == qc {
                q = None;
            }
            continue;
        }
        match c {
            '\'' | '"' => q = Some(c),
            '[' => depth += 1,
            ']' => depth -= 1,
            '|' if depth == 0 => {
                branches.push(expr[start..i].trim().to_string());
                start = i + 1;
            }
            _ => {}
        }
    }
    if q.is_some() || depth != 0 {
        return Err(format!("XPath 括号/引号不闭合: {expr}"));
    }
    branches.push(expr[start..].trim().to_string());
    let mut out: Vec<Vec<Step>> = Vec::new();
    for b in &branches {
        if b.is_empty() {
            continue; // 空联合分支忽略（末尾 / 多余的 |）
        }
        out.push(parse_single_xpath(b)?);
    }
    if out.is_empty() {
        return Err(format!("XPath「{expr}」为空（没有任何可解析的分支）"));
    }
    Ok(out)
}

/// 解析单条分支（`.` 开头 = 相对上下文求值）。
///
/// [lc-1624] **空步进容错**（这是「空 XPath 步进」报错的根因）：
/// 社区规则里出现过 `chapterRoads = "//"`（内置 aafun 就是），以及末尾 / 相邻多写 `/`
/// 的笔误（`//div//`、`//a///b`）。原实现把空段丢给 `parse_step` 直接报
/// 「空 XPath 步进」，于是**整个源**的选集/搜索链路全挂。现在：
///   · 相邻或末尾的空段直接忽略（等价于少写一个 `/`）；
///   · 若最终一个步进都没有（`//` / `/` / `.`），表示「上下文节点本身」，返回空步进列表
///     （求值即原样返回上下文 —— aafun 的 `//` 正是这个语义：以根为唯一"线路"）。
pub(super) fn parse_single_xpath(expr: &str) -> Result<Vec<Step>, String> {
    let mut s = expr.trim();
    let mut relative = false;
    if let Some(rest) = s.strip_prefix('.') {
        relative = true;
        s = rest;
    }
    let mut steps = Vec::new();
    let mut i = 0usize;
    while i < s.len() {
        let axis = if s[i..].starts_with("//") {
            i += 2;
            Axis::Desc
        } else if s[i..].starts_with('/') {
            i += 1;
            Axis::Child
        } else if steps.is_empty() && relative {
            // ".tag" 形态不合法，但 ".//a" 已在上面被剥成 "//a" / "/a"，这里兜住
            Axis::Child
        } else {
            return Err(format!(
                "XPath「{expr}」语法错误：第 {} 个字符处缺少起始 /（步进之间只能由 / 或 // 分隔）",
                i + 1
            ));
        };
        // 抠一个步进（遇到深度 0 且不在引号内的 '/' 停）
        let start = i;
        let mut depth = 0i32;
        let mut q: Option<char> = None;
        while i < s.len() {
            let c = s[i..].chars().next().unwrap();
            if let Some(qc) = q {
                if c == qc {
                    q = None;
                }
            } else {
                match c {
                    '\'' | '"' => q = Some(c),
                    '[' => depth += 1,
                    ']' => depth -= 1,
                    '/' if depth == 0 => break,
                    _ => {}
                }
            }
            i += c.len_utf8();
        }
        if q.is_some() || depth != 0 {
            return Err(format!("XPath「{expr}」谓词括号/引号不闭合"));
        }
        let seg = s[start..i].trim();
        if seg.is_empty() {
            // 相邻 / 末尾多写的分隔符：忽略这一段（能解析就解析）
            continue;
        }
        steps.push(parse_step(seg, axis)?);
    }
    Ok(steps)
}

// ── 求值（基于 scraper 的 html5ever DOM）──

use ego_tree::NodeId;
use scraper::Html;

pub(super) enum EvalOut {
    Nodes(Vec<NodeId>),
    Str(Vec<String>),
}

pub(super) fn name_of(doc: &Html, id: NodeId) -> String {
    match doc.tree.get(id).map(|n| n.value()) {
        Some(scraper::node::Node::Element(el)) => el.name().to_string(),
        _ => String::new(),
    }
}

pub(super) fn attr_of(doc: &Html, id: NodeId, name: &str) -> Option<String> {
    match doc.tree.get(id).map(|n| n.value()) {
        Some(scraper::node::Node::Element(el)) => el.attr(name).map(|s| s.to_string()),
        _ => None,
    }
}

pub(super) fn text_of(doc: &Html, id: NodeId) -> String {
    let mut s = String::new();
    if let Some(node) = doc.tree.get(id) {
        for n in node.descendants() {
            if let scraper::node::Node::Text(t) = n.value() {
                s.push_str(t);
            }
        }
    }
    s
}

pub(super) fn apply_preds(doc: &Html, list: &[NodeId], preds: &[Pred]) -> Vec<NodeId> {
    list.iter()
        .enumerate()
        .filter(|(i, id)| {
            let id = **id;
            preds.iter().all(|p| match p {
                Pred::Pos(n) => i + 1 == *n,
                Pred::Eq(a, v) => attr_of(doc, id, a).as_deref() == Some(v.as_str()),
                Pred::Contains(a, v) => attr_of(doc, id, a)
                    .map(|s| s.contains(v.as_str()))
                    .unwrap_or(false),
                Pred::StartsWith(a, v) => attr_of(doc, id, a)
                    .map(|s| s.starts_with(v.as_str()))
                    .unwrap_or(false),
            })
        })
        .map(|(_, id)| *id)
        .collect()
}

pub(super) fn eval_xpath(doc: &Html, ctx: &[NodeId], branches: &[Vec<Step>]) -> Result<EvalOut, String> {
    let mut out_nodes: Vec<NodeId> = Vec::new();
    let mut seen: HashSet<NodeId> = HashSet::new();
    let mut out_str: Vec<String> = Vec::new();
    let mut any_str = false;
    for steps in branches {
        match eval_single_xpath(doc, ctx, steps)? {
            EvalOut::Nodes(v) => {
                for n in v {
                    if seen.insert(n) {
                        out_nodes.push(n);
                    }
                }
            }
            EvalOut::Str(v) => {
                any_str = true;
                for s in v {
                    if !out_str.contains(&s) {
                        out_str.push(s);
                    }
                }
            }
        }
    }
    Ok(if any_str {
        EvalOut::Str(out_str)
    } else {
        EvalOut::Nodes(out_nodes)
    })
}

pub(super) fn eval_single_xpath(doc: &Html, ctx: &[NodeId], steps: &[Step]) -> Result<EvalOut, String> {
    let mut cur: Vec<NodeId> = ctx.to_vec();
    for (si, st) in steps.iter().enumerate() {
        match &st.test {
            Test::Attr(a) => {
                if si + 1 != steps.len() {
                    return Err("@attr 只能作为最后一步".into());
                }
                let vals = cur
                    .iter()
                    .filter_map(|id| attr_of(doc, *id, a))
                    .collect::<Vec<_>>();
                return Ok(EvalOut::Str(vals));
            }
            Test::Text => {
                if si + 1 != steps.len() {
                    return Err("text() 只能作为最后一步".into());
                }
                let vals = cur.iter().map(|id| text_of(doc, *id)).collect::<Vec<_>>();
                return Ok(EvalOut::Str(vals));
            }
            Test::Any | Test::Tag(_) => {
                let mut out: Vec<NodeId> = Vec::new();
                let mut seen: HashSet<NodeId> = HashSet::new();
                let tag_of = |cid: NodeId| -> bool {
                    match &st.test {
                        Test::Any => true,
                        Test::Tag(t) => name_of(doc, cid).eq_ignore_ascii_case(t),
                        _ => false,
                    }
                };
                // ⚠ XPath 规范语义：`//div[2]` = /descendant-or-self::node()/child::div[2]
                // —— 谓词按**每个父节点各自的子列表**求值（"每家的第 2 个"），
                // 不是合并成一个大列表后取第 2 个。child 轴天然按上下文分开，这里
                // desc 轴必须同样展开成「descendant-or-self 逐节点走 child 轴」。
                for id in &cur {
                    let Some(node) = doc.tree.get(*id) else { continue };
                    match st.axis {
                        Axis::Desc => {
                            for d in std::iter::once(*id).chain(node.descendants().map(|n| n.id())) {
                                let Some(dn) = doc.tree.get(d) else { continue };
                                let children: Vec<NodeId> = dn
                                    .children()
                                    .filter(|n| n.value().is_element())
                                    .map(|n| n.id())
                                    .filter(|cid| tag_of(*cid))
                                    .collect();
                                for k in apply_preds(doc, &children, &st.preds) {
                                    if seen.insert(k) {
                                        out.push(k);
                                    }
                                }
                            }
                        }
                        Axis::Child => {
                            let children: Vec<NodeId> = node
                                .children()
                                .filter(|n| n.value().is_element())
                                .map(|n| n.id())
                                .filter(|cid| tag_of(*cid))
                                .collect();
                            for k in apply_preds(doc, &children, &st.preds) {
                                if seen.insert(k) {
                                    out.push(k);
                                }
                            }
                        }
                        Axis::SelfAxis => {
                            // 上下文节点本身（要求是元素），谓词按单元素列表求值
                            if node.value().is_element() && tag_of(*id) {
                                let one = [*id];
                                for k in apply_preds(doc, &one, &st.preds) {
                                    if seen.insert(k) {
                                        out.push(k);
                                    }
                                }
                            }
                        }
                        Axis::FollowingSibling => {
                            let sibs: Vec<NodeId> = std::iter::successors(node.next_sibling(), |n| {
                                n.next_sibling()
                            })
                            .filter(|n| n.value().is_element())
                            .map(|n| n.id())
                            .filter(|cid| tag_of(*cid))
                            .collect();
                            for k in apply_preds(doc, &sibs, &st.preds) {
                                if seen.insert(k) {
                                    out.push(k);
                                }
                            }
                        }
                    }
                }
                cur = out;
            }
        }
    }
    Ok(EvalOut::Nodes(cur))
}

pub(super) fn eval_nodes(doc: &Html, ctx: &[NodeId], expr: &str) -> Result<Vec<NodeId>, String> {
    match eval_xpath(doc, ctx, &parse_xpath(expr)?)? {
        EvalOut::Nodes(v) => Ok(v),
        EvalOut::Str(_) => Err(format!("XPath「{expr}」应定位到节点而不是属性/文本")),
    }
}


pub(super) fn json_path<'a>(root: &'a Value, path: &str) -> Option<Vec<&'a Value>> {
    // 支持 `$.a.b[*]`、`$[*]`（根数组，xfdmnext 用）与 `$`（原样）
    let mut p = path.trim().strip_prefix('$')?;
    if let Some(rest) = p.strip_prefix('.') {
        p = rest;
    }
    let mut cur: Vec<&Value> = vec![root];
    if p.is_empty() {
        return Some(cur);
    }
    for seg in p.split('.') {
        let (key, wildcard) = match seg.strip_suffix("[*]") {
            Some(k) => (k, true),
            None => (seg, false),
        };
        let mut next = Vec::new();
        for v in &cur {
            // key 为空 = 通配作用在当前值本身（`$[*]` 首段）
            let targets: Vec<&Value> = if key.is_empty() {
                vec![*v]
            } else {
                v.get(key).into_iter().collect()
            };
            for hit in targets {
                if wildcard {
                    match hit.as_array() {
                        Some(arr) => next.extend(arr.iter()),
                        // 通配作用在非数组上：部分 API 单条返回对象，容错当单元素
                        None => next.push(hit),
                    }
                } else {
                    next.push(hit);
                }
            }
        }
        cur = next;
    }
    Some(cur)
}

pub(super) fn json_path_str(v: &Value, path: &str) -> Option<String> {
    let vals = json_path(v, path)?;
    match vals.first()? {
        Value::String(s) => Some(s.trim().to_string()),
        Value::Number(n) => {
            // sorani 的 episodeOrder 是 1.0 这类浮点：整数值渲染成 "1"（拼 episodePage
            // 模板时 "/episode/1.0" 会 404；对齐 Dart int/dart 的直觉输出）
            if let Some(f) = n.as_f64() {
                if f.fract() == 0.0 && f.abs() < 9e15 {
                    return Some(format!("{}", f as i64));
                }
            }
            Some(n.to_string())
        }
        Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}

