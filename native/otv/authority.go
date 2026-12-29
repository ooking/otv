package main

import (
	"net/netip"
	"strings"
)

// Pin the socket to a screened IP without replacing the TLS or WebSocket authority.
func preserveAuthority(node map[string]any, host string) {
	sni, _ := node["sni"].(string)
	serverName, _ := node["servername"].(string)
	_, parseErr := netip.ParseAddr(host)
	domain := parseErr != nil
	if node["type"] == "vmess" || node["type"] == "vless" {
		if serverName == "" {
			serverName = sni
		}
		if node["network"] == "ws" {
			opts, _ := node["ws-opts"].(map[string]any)
			if opts == nil {
				opts = make(map[string]any)
				node["ws-opts"] = opts
			}
			headers, _ := opts["headers"].(map[string]any)
			if headers == nil {
				headers = make(map[string]any)
				if values, ok := opts["headers"].(map[string]string); ok {
					for k, v := range values {
						headers[k] = v
					}
				}
				opts["headers"] = headers
			}
			for key, value := range headers {
				if strings.EqualFold(key, "Host") && value != "" {
					// Mihomo uses the explicit WS Host as its TLS fallback.
					if serverName != "" {
						node["servername"] = serverName
					}
					return
				}
			}
			if domain {
				headers["Host"] = host
			}
		}
		if serverName == "" && domain {
			serverName = host
		}
		if serverName != "" {
			node["servername"] = serverName
		}
	} else if sni == "" {
		if serverName != "" {
			node["sni"] = serverName
		} else if domain {
			node["sni"] = host
		}
	}
}
