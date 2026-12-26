// Package bridge —— webrs_xpath.go：纯 Go 标准库宽容 HTML DOM 树与 XPath 子集求值引擎。
//
// 1:1 对齐桌面 Rust src-tauri/src/webrs/xpath.rs：
//   · 支持 union（|）、descendant（//）、child（/）、self::、following-sibling::；
//   · 支持标签名、通配 *、@attr、text()；
//   · 支持谓词 [n]（1-based 位置索引，严格按各父节点各自子列表求值）、[@a='v']、[contains(@a,'v')]、[starts-with(@a,'v')]；
//   · 宽容 HTML 构建器正确处理 HTML5 空元素（img/input/br/hr/meta/link/source 等）、<script>/<style> 原始文本与常见实体解码。
package bridge

import (
	"fmt"
	"html"
	"strconv"
	"strings"
)

type htmlNodeType int

const (
	htmlDocumentNode htmlNodeType = iota
	htmlElementNode
	htmlTextNode
)

type htmlNode struct {
	Type     htmlNodeType
	Tag      string // 小写标签名
	Text     string
	Attrs    map[string]string // 小写属性名 → 解码后的值
	Parent   *htmlNode
	Children []*htmlNode
	// 同父节点下的位置索引，便于 O(1) 访问 following-sibling
	ChildIdx int
}

var htmlVoidTags = map[string]bool{
	"area": true, "base": true, "br": true, "col": true, "embed": true,
	"hr": true, "img": true, "input": true, "link": true, "meta": true,
	"param": true, "source": true, "track": true, "wbr": true,
}

func (n *htmlNode) appendChild(c *htmlNode) {
	c.Parent = n
	c.ChildIdx = len(n.Children)
	n.Children = append(n.Children, c)
}

func (n *htmlNode) textContent() string {
	var b strings.Builder
	var walk func(*htmlNode)
	walk = func(cur *htmlNode) {
		if cur.Type == htmlTextNode {
			b.WriteString(cur.Text)
			return
		}
		for _, ch := range cur.Children {
			walk(ch)
		}
	}
	walk(n)
	return strings.TrimSpace(b.String())
}

func (n *htmlNode) attr(name string) (string, bool) {
	if n.Attrs == nil {
		return "", false
	}
	v, ok := n.Attrs[strings.ToLower(name)]
	return v, ok
}

// parseWebrsHTML 宽容解析任意真实网页 HTML 为节点树（零外部依赖）。
func parseWebrsHTML(src string) *htmlNode {
	doc := &htmlNode{Type: htmlDocumentNode}
	stack := []*htmlNode{doc}
	n := len(src)
	i := 0

	pushText := func(raw string) {
		if raw == "" {
			return
		}
		cur := stack[len(stack)-1]
		cur.appendChild(&htmlNode{Type: htmlTextNode, Text: html.UnescapeString(raw)})
	}

	for i < n {
		lt := strings.IndexByte(src[i:], '<')
		if lt < 0 {
			pushText(src[i:])
			break
		}
		if lt > 0 {
			pushText(src[i : i+lt])
		}
		i += lt

		// HTML 注释 <!-- ... -->
		if strings.HasPrefix(src[i:], "<!--") {
			if end := strings.Index(src[i+4:], "-->"); end >= 0 {
				i = i + 4 + end + 3
				continue
			}
			break
		}
		// DOCTYPE / CDATA / 处理指令 <!...> 或 <?...>
		if i+1 < n && (src[i+1] == '!' || src[i+1] == '?') {
			if end := strings.IndexByte(src[i+2:], '>'); end >= 0 {
				i = i + 2 + end + 1
				continue
			}
			break
		}
		// 闭合标签 </tag>
		if i+1 < n && src[i+1] == '/' {
			end := strings.IndexByte(src[i+2:], '>')
			if end < 0 {
				break
			}
			tag := strings.ToLower(strings.TrimSpace(src[i+2 : i+2+end]))
			if sp := strings.IndexAny(tag, " \t\r\n"); sp >= 0 {
				tag = tag[:sp]
			}
			// 向上回溯最多 24 层匹配开标签，避免坏 HTML 误清整个文档栈
			minDepth := len(stack) - 24
			if minDepth < 1 {
				minDepth = 1
			}
			for j := len(stack) - 1; j >= minDepth; j-- {
				if stack[j].Tag == tag {
					stack = stack[:j]
					break
				}
			}
			i = i + 2 + end + 1
			continue
		}

		// 开始标签 <tag attr="val" ...>
		if i+1 >= n || !isHTMLTagStart(src[i+1]) {
			pushText("<")
			i++
			continue
		}
		j := i + 1
		for j < n && isHTMLTagChar(src[j]) {
			j++
		}
		tag := strings.ToLower(src[i+1 : j])
		attrs := map[string]string{}
		selfClosing := false

		for j < n {
			for j < n && isHTMLSpace(src[j]) {
				j++
			}
			if j >= n {
				break
			}
			if src[j] == '>' {
				j++
				break
			}
			if src[j] == '/' {
				selfClosing = true
				j++
				if j < n && src[j] == '>' {
					j++
					break
				}
				continue
			}
			// 属性名
			aStart := j
			for j < n && !isHTMLSpace(src[j]) && src[j] != '=' && src[j] != '>' && src[j] != '/' {
				j++
			}
			aName := strings.ToLower(src[aStart:j])
			for j < n && isHTMLSpace(src[j]) {
				j++
			}
			aVal := ""
			if j < n && src[j] == '=' {
				j++
				for j < n && isHTMLSpace(src[j]) {
					j++
				}
				if j < n && (src[j] == '"' || src[j] == '\'') {
					q := src[j]
					j++
					vStart := j
					for j < n && src[j] != q {
						j++
					}
					aVal = html.UnescapeString(src[vStart:j])
					if j < n && src[j] == q {
						j++
					}
				} else {
					vStart := j
					for j < n && !isHTMLSpace(src[j]) && src[j] != '>' {
						j++
					}
					aVal = html.UnescapeString(src[vStart:j])
				}
			}
			if aName != "" {
				attrs[aName] = aVal
			}
		}

		node := &htmlNode{
			Type:  htmlElementNode,
			Tag:   tag,
			Attrs: attrs,
		}
		stack[len(stack)-1].appendChild(node)
		i = j

		// <script> / <style> 原始文本直跳到对应闭合标签，避免内部 JS `<` 破坏 DOM
		if !selfClosing && (tag == "script" || tag == "style") {
			closeNeedle := "</" + tag
			lowerRest := strings.ToLower(src[i:])
			if pos := strings.Index(lowerRest, closeNeedle); pos >= 0 {
				node.appendChild(&htmlNode{Type: htmlTextNode, Text: src[i : i+pos]})
				if gt := strings.IndexByte(src[i+pos:], '>'); gt >= 0 {
					i = i + pos + gt + 1
				} else {
					i = n
				}
				continue
			}
		}

		if !selfClosing && !htmlVoidTags[tag] {
			stack = append(stack, node)
		}
	}

	return doc
}

func isHTMLTagStart(c byte) bool {
	return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
}

func isHTMLTagChar(c byte) bool {
	return isHTMLTagStart(c) || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == ':'
}

func isHTMLSpace(c byte) bool {
	return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f'
}

// ───────────────────────── XPath 子集解析与求值 ─────────────────────────

type xpAxis int

const (
	xpAxisChild xpAxis = iota
	xpAxisDesc
	xpAxisSelf
	xpAxisFollowingSibling
)

type xpTestKind int

const (
	xpTestTag xpTestKind = iota
	xpTestAny
	xpTestAttr
	xpTestText
)

type xpPredKind int

const (
	xpPredPos xpPredKind = iota
	xpPredEq
	xpPredContains
	xpPredStartsWith
)

type xpPred struct {
	Kind xpPredKind
	Pos  int
	Attr string
	Val  string
}

type xpStep struct {
	Axis  xpAxis
	Kind  xpTestKind
	Name  string
	Preds []xpPred
}

type xpEvalResult struct {
	IsStr bool
	Nodes []*htmlNode
	Strs  []string
}

func xpUnquote(s string) string {
	t := strings.TrimSpace(s)
	if len(t) >= 2 && ((t[0] == '\'' && t[len(t)-1] == '\'') || (t[0] == '"' && t[len(t)-1] == '"')) {
		return t[1 : len(t)-1]
	}
	return t
}

func parseXpPred(raw string) (xpPred, error) {
	p := strings.TrimSpace(raw)
	if p == "" {
		return xpPred{}, fmt.Errorf("空谓词")
	}
	if n, err := strconv.Atoi(p); err == nil && n > 0 {
		return xpPred{Kind: xpPredPos, Pos: n}, nil
	}
	if strings.HasPrefix(p, "starts-with(") && strings.HasSuffix(p, ")") {
		inner := p[len("starts-with(") : len(p)-1]
		left, right, ok := strings.Cut(inner, ",")
		if !ok {
			return xpPred{}, fmt.Errorf("starts-with() 需要两个参数")
		}
		attr := strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(left), "@"))
		return xpPred{Kind: xpPredStartsWith, Attr: attr, Val: xpUnquote(right)}, nil
	}
	if strings.HasPrefix(p, "contains(") && strings.HasSuffix(p, ")") {
		inner := p[len("contains(") : len(p)-1]
		left, right, ok := strings.Cut(inner, ",")
		if !ok {
			return xpPred{}, fmt.Errorf("contains() 需要两个参数")
		}
		attr := strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(left), "@"))
		return xpPred{Kind: xpPredContains, Attr: attr, Val: xpUnquote(right)}, nil
	}
	if left, right, ok := strings.Cut(p, "="); ok {
		l := strings.TrimSpace(left)
		if !strings.HasPrefix(l, "@") {
			return xpPred{}, fmt.Errorf("等值谓词左边必须是 @attr: %s", p)
		}
		return xpPred{Kind: xpPredEq, Attr: strings.TrimSpace(l[1:]), Val: xpUnquote(right)}, nil
	}
	return xpPred{}, fmt.Errorf("不支持的谓词: %s", p)
}

func parseXpStep(raw string, defaultAxis xpAxis) (xpStep, error) {
	s := strings.TrimSpace(raw)
	if s == "" {
		return xpStep{}, fmt.Errorf("空 XPath 步进")
	}
	axis := defaultAxis
	switch {
	case strings.HasPrefix(s, "self::"):
		axis = xpAxisSelf
		s = strings.TrimSpace(strings.TrimPrefix(s, "self::"))
	case strings.HasPrefix(s, "following-sibling::"):
		axis = xpAxisFollowingSibling
		s = strings.TrimSpace(strings.TrimPrefix(s, "following-sibling::"))
	case s == ".." || strings.HasPrefix(s, "../"):
		return xpStep{}, fmt.Errorf("暂不支持父节点轴 ..")
	}
	if strings.HasPrefix(s, "@") {
		name := strings.TrimSpace(s[1:])
		if name == "" || strings.ContainsAny(name, "[/") {
			return xpStep{}, fmt.Errorf("属性步进写法不支持: %s", s)
		}
		return xpStep{Axis: axis, Kind: xpTestAttr, Name: name}, nil
	}
	if s == "text()" {
		return xpStep{Axis: axis, Kind: xpTestText}, nil
	}

	tag := s
	rest := ""
	if idx := strings.IndexByte(s, '['); idx >= 0 {
		tag = s[:idx]
		rest = s[idx:]
	}
	step := xpStep{Axis: axis}
	if strings.TrimSpace(tag) == "*" {
		step.Kind = xpTestAny
	} else {
		step.Kind = xpTestTag
		step.Name = strings.ToLower(strings.TrimSpace(tag))
	}

	for len(rest) > 0 {
		st := strings.IndexByte(rest, '[')
		if st < 0 {
			break
		}
		depth := 0
		var q byte
		end := -1
		for idx := st; idx < len(rest); idx++ {
			c := rest[idx]
			if q != 0 {
				if c == q {
					q = 0
				}
				continue
			}
			if c == '\'' || c == '"' {
				q = c
			} else if c == '[' {
				depth++
			} else if c == ']' {
				depth--
				if depth == 0 {
					end = idx
					break
				}
			}
		}
		if end < 0 {
			return xpStep{}, fmt.Errorf("谓词缺少右中括号: %s", raw)
		}
		pred, err := parseXpPred(rest[st+1 : end])
		if err != nil {
			return xpStep{}, err
		}
		step.Preds = append(step.Preds, pred)
		rest = rest[end+1:]
	}
	return step, nil
}

// splitXpUnion 按引号和方括号外的 `|` 拆分为多个分支。
func splitXpUnion(expr string) []string {
	var parts []string
	depth := 0
	var q byte
	start := 0
	for i := 0; i < len(expr); i++ {
		c := expr[i]
		if q != 0 {
			if c == q {
				q = 0
			}
			continue
		}
		if c == '\'' || c == '"' {
			q = c
		} else if c == '[' {
			depth++
		} else if c == ']' && depth > 0 {
			depth--
		} else if c == '|' && depth == 0 {
			parts = append(parts, strings.TrimSpace(expr[start:i]))
			start = i + 1
		}
	}
	parts = append(parts, strings.TrimSpace(expr[start:]))
	return parts
}

func parseXpPath(expr string) ([]xpStep, error) {
	s := strings.TrimSpace(expr)
	if s == "" || s == "//" || s == "/" || s == "." {
		return nil, nil // 空/根选择器：保留当前上下文（对齐 aafun 的 chapterRoads="//"）
	}
	var steps []xpStep
	i := 0
	n := len(s)
	for i < n {
		axis := xpAxisChild
		if strings.HasPrefix(s[i:], "//") {
			axis = xpAxisDesc
			i += 2
		} else if s[i] == '/' {
			axis = xpAxisChild
			i++
		}
		if i >= n {
			break
		}
		segStart := i
		depth := 0
		var q byte
		for i < n {
			c := s[i]
			if q != 0 {
				if c == q {
					q = 0
				}
				i++
				continue
			}
			if c == '\'' || c == '"' {
				q = c
			} else if c == '[' {
				depth++
			} else if c == ']' && depth > 0 {
				depth--
			} else if c == '/' && depth == 0 {
				break
			}
			i++
		}
		seg := strings.TrimSpace(s[segStart:i])
		if seg == "" || seg == "." {
			continue
		}
		step, err := parseXpStep(seg, axis)
		if err != nil {
			return nil, err
		}
		steps = append(steps, step)
	}
	return steps, nil
}

func applyXpPreds(nodes []*htmlNode, preds []xpPred) []*htmlNode {
	cur := nodes
	for _, p := range preds {
		if len(cur) == 0 {
			return nil
		}
		if p.Kind == xpPredPos {
			if p.Pos >= 1 && p.Pos <= len(cur) {
				cur = []*htmlNode{cur[p.Pos-1]}
			} else {
				return nil
			}
			continue
		}
		var next []*htmlNode
		for _, nd := range cur {
			val, ok := nd.attr(p.Attr)
			if !ok {
				continue
			}
			switch p.Kind {
			case xpPredEq:
				if val == p.Val {
					next = append(next, nd)
				}
			case xpPredContains:
				if strings.Contains(val, p.Val) {
					next = append(next, nd)
				}
			case xpPredStartsWith:
				if strings.HasPrefix(val, p.Val) {
					next = append(next, nd)
				}
			}
		}
		cur = next
	}
	return cur
}

func evalXpBranch(ctx []*htmlNode, steps []xpStep) (xpEvalResult, error) {
	cur := append([]*htmlNode(nil), ctx...)
	for _, st := range steps {
		switch st.Kind {
		case xpTestAttr:
			var vals []string
			for _, nd := range cur {
				if v, ok := nd.attr(st.Name); ok {
					vals = append(vals, v)
				}
			}
			return xpEvalResult{IsStr: true, Strs: vals}, nil
		case xpTestText:
			var vals []string
			for _, nd := range cur {
				if t := nd.textContent(); t != "" {
					vals = append(vals, t)
				}
			}
			return xpEvalResult{IsStr: true, Strs: vals}, nil
		default:
			var out []*htmlNode
			seen := map[*htmlNode]bool{}
			matchTag := func(nd *htmlNode) bool {
				if nd.Type != htmlElementNode {
					return false
				}
				if st.Kind == xpTestAny {
					return true
				}
				return nd.Tag == st.Name
			}
			addList := func(cands []*htmlNode) {
				for _, hit := range applyXpPreds(cands, st.Preds) {
					if !seen[hit] {
						seen[hit] = true
						out = append(out, hit)
					}
				}
			}

			for _, nd := range cur {
				switch st.Axis {
				case xpAxisDesc:
					// 规范展开：对每个 descendant-or-self 分别在自身 children 上求值
					var walkDesc func(*htmlNode)
					walkDesc = func(curN *htmlNode) {
						var kids []*htmlNode
						for _, ch := range curN.Children {
							if matchTag(ch) {
								kids = append(kids, ch)
							}
						}
						addList(kids)
						for _, ch := range curN.Children {
							if ch.Type == htmlElementNode {
								walkDesc(ch)
							}
						}
					}
					walkDesc(nd)
				case xpAxisChild:
					var kids []*htmlNode
					for _, ch := range nd.Children {
						if matchTag(ch) {
							kids = append(kids, ch)
						}
					}
					addList(kids)
				case xpAxisSelf:
					if matchTag(nd) {
						addList([]*htmlNode{nd})
					}
				case xpAxisFollowingSibling:
					if nd.Parent != nil {
						var sibs []*htmlNode
						for k := nd.ChildIdx + 1; k < len(nd.Parent.Children); k++ {
							ch := nd.Parent.Children[k]
							if matchTag(ch) {
								sibs = append(sibs, ch)
							}
						}
						addList(sibs)
					}
				}
			}
			cur = out
		}
	}
	return xpEvalResult{Nodes: cur}, nil
}

func evalWebrsXPath(doc *htmlNode, ctx []*htmlNode, expr string) (xpEvalResult, error) {
	_ = doc
	branches := splitXpUnion(expr)
	if len(branches) == 1 {
		steps, err := parseXpPath(branches[0])
		if err != nil {
			return xpEvalResult{}, err
		}
		return evalXpBranch(ctx, steps)
	}
	var allNodes []*htmlNode
	var allStrs []string
	seen := map[*htmlNode]bool{}
	anyStr := false
	for _, br := range branches {
		if br == "" {
			continue
		}
		steps, err := parseXpPath(br)
		if err != nil {
			return xpEvalResult{}, err
		}
		res, err := evalXpBranch(ctx, steps)
		if err != nil {
			return xpEvalResult{}, err
		}
		if res.IsStr {
			anyStr = true
			allStrs = append(allStrs, res.Strs...)
		} else {
			for _, nd := range res.Nodes {
				if !seen[nd] {
					seen[nd] = true
					allNodes = append(allNodes, nd)
				}
			}
		}
	}
	if anyStr && len(allNodes) == 0 {
		return xpEvalResult{IsStr: true, Strs: allStrs}, nil
	}
	return xpEvalResult{Nodes: allNodes}, nil
}

func evalWebrsXPathNodes(doc *htmlNode, ctx []*htmlNode, expr string) ([]*htmlNode, error) {
	res, err := evalWebrsXPath(doc, ctx, expr)
	if err != nil {
		return nil, err
	}
	if res.IsStr {
		return nil, fmt.Errorf("XPath「%s」应定位到节点而不是属性或文本", expr)
	}
	return res.Nodes, nil
}
