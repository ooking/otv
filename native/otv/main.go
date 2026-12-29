// The app owns the loopback listener. Only outbound adapters are built from user data.
package main

import "C"
import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unsafe"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/common/convert"
	M "github.com/metacubex/mihomo/constant"
	logging "github.com/metacubex/mihomo/log"
	"gopkg.in/yaml.v3"
)

type endpoint struct {
	key        [32]byte
	name, auth string
	port       int
	proxy      M.Proxy
	server     *http.Server
	used       atomic.Int64
}

var lock sync.Mutex
var endpoints []*endpoint
var probes []*endpoint

func init() { logging.SetLevel(logging.SILENT) }

func main() {}

func allowed(node map[string]any) bool {
	switch node["type"] {
	case "ss", "ssr", "vmess", "vless", "trojan", "http", "socks5", "hysteria2", "tuic", "anytls":
	default:
		return false
	}
	host, _ := node["server"].(string)
	if !validHost(host) || node["port"] == nil {
		return false
	}
	for _, k := range []string{"interface-name", "routing-mark", "dialer-proxy", "certificate",
		"private-key", "ca", "ca-str", "ip-version", "tfo", "smux"} {
		delete(node, k)
	}
	node["skip-cert-verify"] = false
	return true
}

func validHost(host string) bool {
	h := strings.ToLower(strings.TrimSuffix(host, "."))
	if h == "" || h == "localhost" || strings.HasSuffix(h, ".localhost") ||
		strings.HasSuffix(h, ".local") || strings.ContainsAny(h, "/%@") {
		return false
	}
	if ip, err := netip.ParseAddr(h); err == nil {
		ip = ip.Unmap()
		return ip.IsGlobalUnicast() && !ip.IsPrivate()
	}
	return strings.Contains(h, ".")
}

func parse(raw []byte) ([]string, map[string]map[string]any) {
	var doc struct{ Proxies []map[string]any }
	if yaml.Unmarshal(raw, &doc) != nil || len(doc.Proxies) == 0 {
		doc.Proxies, _ = convert.ConvertsV2Ray(raw)
	}
	names := []string{}
	nodes := make(map[string]map[string]any)
	for _, n := range doc.Proxies {
		name, _ := n["name"].(string)
		if len(name) == 0 || len(name) > 128 || nodes[name] != nil || !allowed(n) {
			continue
		}
		names = append(names, name)
		nodes[name] = n
		if len(names) == 512 {
			break
		}
	}
	return names, nodes
}

func output(v any) *C.char {
	b, err := json.Marshal(v)
	if err != nil {
		return nil
	}
	return C.CString(string(b))
}

//export OTV
func OTV(data *C.char, size C.int, target *C.char, length C.int, probe C.int) (out *C.char) {
	defer func() {
		if recover() != nil {
			out = nil
		}
	}()
	lock.Lock()
	defer lock.Unlock()
	raw := C.GoBytes(unsafe.Pointer(data), size)
	name := C.GoStringN(target, length)
	key := sha256.Sum256(raw)
	// A sweep must never evict a player or a playlist download.
	pool, limit := &endpoints, 8
	if probe != 0 {
		pool, limit = &probes, 2
	}
	for _, e := range *pool {
		if e.key == key && e.name == name {
			e.used.Store(time.Now().UnixNano())
			return output([]any{e.port, e.auth})
		}
	}
	var proxy M.Proxy
	if !(len(raw) == 1 && raw[0] == 0 && name == "http-direct") {
		names, nodes := parse(raw)
		if length == 0 {
			return output(names)
		}
		if nodes[name] == nil {
			return output([]string{"nodeMissing"})
		}
		// Keep the node endpoint public, and dial exactly the IP that passed screening.
		node := nodes[name]
		host := node["server"].(string)
		preserveAuthority(node, host)
		if _, err := netip.ParseAddr(host); err != nil {
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()
			addresses, err := net.DefaultResolver.LookupNetIP(ctx, "ip", host)
			if err != nil || len(addresses) == 0 {
				return output([]string{"nodeDns"})
			}
			var ip netip.Addr
			for _, addr := range addresses {
				addr = addr.Unmap()
				if !validHost(addr.String()) {
					continue
				}
				if !ip.IsValid() || addr.Is4() {
					ip = addr
				}
				if ip.Is4() {
					break
				}
			}
			if !ip.IsValid() {
				return output([]string{"nodeBlocked"})
			}
			node["server"] = ip.String()
		}
		var err error
		proxy, err = adapter.ParseProxy(node)
		if err != nil {
			return output([]string{"nodeConfig"})
		}
	}
	token := make([]byte, 24)
	if _, err := rand.Read(token); err != nil {
		if proxy != nil {
			proxy.Close()
		}
		return nil
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		if proxy != nil {
			proxy.Close()
		}
		return nil
	}
	auth := "Basic " + base64.StdEncoding.EncodeToString([]byte("otv:"+base64.RawURLEncoding.EncodeToString(token)))
	e := &endpoint{key: key, name: name, proxy: proxy, auth: auth, port: ln.Addr().(*net.TCPAddr).Port}
	e.used.Store(time.Now().UnixNano())
	e.server = &http.Server{Handler: e, ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 20 * time.Second, MaxHeaderBytes: 32768}
	if len(*pool) >= limit {
		i := 0
		for j, old := range *pool {
			if old.used.Load() < (*pool)[i].used.Load() {
				i = j
			}
		}
		(*pool)[i].close()
		(*pool)[i] = e
	} else {
		*pool = append(*pool, e)
	}
	go e.server.Serve(ln)
	return output([]any{e.port, auth})
}

func (e *endpoint) close() {
	e.server.Close()
	if e.proxy != nil {
		e.proxy.Close()
	}
}

//export StopOTV
func StopOTV() {
	lock.Lock()
	defer lock.Unlock()
	for _, e := range endpoints {
		e.close()
	}
	endpoints = nil
	for _, e := range probes {
		e.close()
	}
	probes = nil
}

func (e *endpoint) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if subtle.ConstantTimeCompare([]byte(r.Header.Get("Proxy-Authorization")), []byte(e.auth)) != 1 {
		w.WriteHeader(407)
		return
	}
	tunnel := r.Method == http.MethodConnect
	if !tunnel {
		target, err := url.Parse(r.Header.Get("X-Otv-Target"))
		if err != nil || target.Scheme != "http" || target.User != nil ||
			(r.Method != "GET" && r.Method != "HEAD") {
			w.WriteHeader(405)
			return
		}
		r.Header.Del("X-Otv-Target")
		r.URL = target
		r.Host = target.Host
	} else if e.proxy == nil {
		w.WriteHeader(403)
		return
	}
	host, port := r.URL.Hostname(), r.URL.Port()
	if port == "" && !tunnel {
		port = "80"
	}
	number, err := strconv.ParseUint(port, 10, 16)
	if err != nil || number == 0 || !validHost(host) {
		w.WriteHeader(403)
		return
	}
	meta := &M.Metadata{NetWork: M.TCP, Host: host, DstPort: uint16(number)}
	if ip, err := netip.ParseAddr(host); err == nil {
		meta.Host = ""
		meta.DstIP = ip.Unmap()
	}
	e.used.Store(time.Now().UnixNano())
	ctx, cancel := context.WithTimeout(r.Context(), 8*time.Second)
	defer cancel()
	var conn net.Conn
	if e.proxy == nil {
		addresses, resolveErr := net.DefaultResolver.LookupNetIP(ctx, "ip", host)
		if resolveErr != nil {
			w.WriteHeader(502)
			return
		}
		for _, addr := range addresses {
			if !validHost(addr.Unmap().String()) {
				continue
			}
			conn, err = (&net.Dialer{}).DialContext(ctx, "tcp", net.JoinHostPort(addr.String(), port))
			if err == nil {
				break
			}
		}
		if conn == nil {
			w.WriteHeader(502)
			return
		}
	} else {
		conn, err = e.proxy.DialContext(ctx, meta)
	}
	if err != nil {
		var cert *tls.CertificateVerificationError
		var timeout net.Error
		switch {
		case errors.As(err, &cert):
			w.WriteHeader(526)
		case errors.As(err, &timeout) && timeout.Timeout():
			w.WriteHeader(504)
		default:
			w.WriteHeader(502)
		}
		return
	}
	defer conn.Close()
	if !tunnel {
		conn.SetDeadline(time.Now().Add(15 * time.Second))
		r.Header.Del("Proxy-Authorization")
		r.Header.Del("Proxy-Connection")
		r.Close = true
		if r.Write(conn) != nil {
			w.WriteHeader(502)
			return
		}
		resp, err := http.ReadResponse(bufio.NewReader(conn), r)
		if err != nil {
			w.WriteHeader(502)
			return
		}
		conn.SetDeadline(time.Time{})
		defer resp.Body.Close()
		for k, values := range resp.Header {
			for _, v := range values {
				w.Header().Add(k, v)
			}
		}
		w.WriteHeader(resp.StatusCode)
		io.Copy(w, resp.Body)
		return
	}
	client, buf, err := w.(http.Hijacker).Hijack()
	if err != nil {
		return
	}
	defer client.Close()
	if _, err = io.WriteString(client, "HTTP/1.1 200 Connection Established\r\n\r\n"); err != nil {
		return
	}
	go func() { io.Copy(conn, buf.Reader); conn.Close() }()
	io.Copy(client, conn)
}
