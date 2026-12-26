// Package cache 提供零外部依赖、线程安全、带容量上限（LRU）与 TTL 过期的内存缓存。
package cache

import (
	"container/list"
	"sync"
	"time"
)

type entry[K comparable, V any] struct {
	key       K
	val       V
	expiresAt time.Time // 零值表示永不过期
}

// Cache 是并发安全的有界 LRU+TTL 缓存。
type Cache[K comparable, V any] struct {
	mu         sync.Mutex
	maxEntries int
	defaultTTL time.Duration
	ll         *list.List
	items      map[K]*list.Element
}

// New 创建有界 LRU 缓存。maxEntries <= 0 时默认 256；defaultTTL <= 0 表示永不过期。
func New[K comparable, V any](maxEntries int, defaultTTL time.Duration) *Cache[K, V] {
	if maxEntries <= 0 {
		maxEntries = 256
	}
	return &Cache[K, V]{
		maxEntries: maxEntries,
		defaultTTL: defaultTTL,
		ll:         list.New(),
		items:      make(map[K]*list.Element, maxEntries),
	}
}

// Get 读取键并更新活跃顺序；已过期则自动淘汰并返回 false。
func (c *Cache[K, V]) Get(key K) (V, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	var zero V
	el, ok := c.items[key]
	if !ok {
		return zero, false
	}
	ent := el.Value.(*entry[K, V])
	if !ent.expiresAt.IsZero() && time.Now().After(ent.expiresAt) {
		c.ll.Remove(el)
		delete(c.items, key)
		return zero, false
	}
	c.ll.MoveToFront(el)
	return ent.val, true
}

// Set 使用默认 TTL 写入键值；超出容量时淘汰最久未使用项。
func (c *Cache[K, V]) Set(key K, val V) {
	c.SetWithTTL(key, val, c.defaultTTL)
}

// SetWithTTL 使用自定义 TTL 写入键值（ttl <= 0 表示永不过期）。
func (c *Cache[K, V]) SetWithTTL(key K, val V, ttl time.Duration) {
	var exp time.Time
	if ttl > 0 {
		exp = time.Now().Add(ttl)
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if el, ok := c.items[key]; ok {
		ent := el.Value.(*entry[K, V])
		ent.val = val
		ent.expiresAt = exp
		c.ll.MoveToFront(el)
		return
	}
	ent := &entry[K, V]{key: key, val: val, expiresAt: exp}
	el := c.ll.PushFront(ent)
	c.items[key] = el
	for c.ll.Len() > c.maxEntries {
		back := c.ll.Back()
		if back == nil {
			break
		}
		old := back.Value.(*entry[K, V])
		c.ll.Remove(back)
		delete(c.items, old.key)
	}
}

// Delete 删除指定键。
func (c *Cache[K, V]) Delete(key K) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if el, ok := c.items[key]; ok {
		c.ll.Remove(el)
		delete(c.items, key)
	}
}

// Clear 清空全部缓存。
func (c *Cache[K, V]) Clear() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.ll.Init()
	clear(c.items)
}

// Len 返回当前内存条目数（含尚未惰性清理的过期项）。
func (c *Cache[K, V]) Len() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.ll.Len()
}
