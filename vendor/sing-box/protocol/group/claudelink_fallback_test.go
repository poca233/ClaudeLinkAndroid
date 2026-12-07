package group

import (
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/urltest"
	N "github.com/sagernet/sing/common/network"
)

type fallbackFixture struct {
	outbound.Adapter
	N.Dialer
}

func TestOrderedFallbackAndRecovery(t *testing.T) {
	first := &fallbackFixture{Adapter: outbound.NewAdapter("test", "first", []string{N.NetworkTCP}, nil)}
	second := &fallbackFixture{Adapter: outbound.NewAdapter("test", "second", []string{N.NetworkTCP}, nil)}
	history := urltest.NewHistoryStorage()
	g := &URLTestGroup{selectionStrategy: "fallback", history: history, outbounds: []adapter.Outbound{first, second}}
	history.StoreURLTestHistory("first", &adapter.URLTestHistory{Time: time.Now(), Delay: 500})
	history.StoreURLTestHistory("second", &adapter.URLTestHistory{Time: time.Now(), Delay: 10})
	check := func(want adapter.Outbound, healthy bool) {
		t.Helper()
		got, ok := g.Select(N.NetworkTCP)
		if got != want || ok != healthy {
			t.Fatalf("selection = %v/%v, want %v/%v", got, ok, want, healthy)
		}
		g.selectedOutboundTCP.Store(got)
	}
	check(first, true) // Priority wins even though the second entry is faster.
	history.DeleteURLTestHistory("first")
	check(second, true)
	history.StoreURLTestHistory("first", &adapter.URLTestHistory{Time: time.Now(), Delay: 500})
	check(first, true) // Return to the recovered preferred entry.
	history.DeleteURLTestHistory("first")
	history.DeleteURLTestHistory("second")
	check(first, false) // Never replace the chain with direct routing.
}

func TestLatencyPolicyStillChoosesFastestEntry(t *testing.T) {
	first := &fallbackFixture{Adapter: outbound.NewAdapter("test", "first", []string{N.NetworkTCP}, nil)}
	second := &fallbackFixture{Adapter: outbound.NewAdapter("test", "second", []string{N.NetworkTCP}, nil)}
	history := urltest.NewHistoryStorage()
	history.StoreURLTestHistory("first", &adapter.URLTestHistory{Time: time.Now(), Delay: 500})
	history.StoreURLTestHistory("second", &adapter.URLTestHistory{Time: time.Now(), Delay: 10})
	g := &URLTestGroup{tolerance: 1, history: history, outbounds: []adapter.Outbound{first, second}}
	g.selectedOutboundTCP.Store(first)
	if got, healthy := g.Select(N.NetworkTCP); got != second || !healthy {
		t.Fatal("lowest latency selection changed")
	}
}
