package main

import (
	"bufio"
	"flag"
	"fmt"
	"io"
	"log"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"syscall"
	"time"
)

const confEndSentinel = "---END-CONF---"

func main() {
	initLocalTimezone()
	log.SetOutput(os.Stderr)
	log.SetFlags(log.Ltime | log.Lmicroseconds)

	listenAddr := flag.String("listen", "127.0.0.1:0", "Local HTTP proxy listen address")
	bootstrapDNSFlag := flag.String("bootstrap-dns", "", "Comma-separated bootstrap DNS IPs for endpoint resolution")
	configFile := flag.String("config", "", "Path to WireGuard .conf file (reads stdin if empty)")
	verbose := flag.Bool("verbose", false, "Enable verbose WireGuard logs")
	flag.Parse()

	var rawConf string
	var stdinScanner *bufio.Scanner
	var keepControlPipe bool

	if *configFile != "" {
		b, err := os.ReadFile(*configFile)
		if err != nil {
			log.Fatalf("failed to read WireGuard config: %v", err)
		}
		rawConf = string(b)
	} else {
		stdinScanner = bufio.NewScanner(os.Stdin)
		stdinScanner.Buffer(make([]byte, 4096), 256*1024)
		var sb strings.Builder
		for stdinScanner.Scan() {
			line := stdinScanner.Text()
			if strings.TrimSpace(line) == confEndSentinel {
				keepControlPipe = true
				break
			}
			sb.WriteString(line)
			sb.WriteByte('\n')
			if sb.Len() > 256*1024 {
				log.Fatalf("WireGuard config exceeds 256 KiB limit")
			}
		}
		if err := stdinScanner.Err(); err != nil && err != io.EOF {
			log.Fatalf("failed to read WireGuard config from stdin: %v", err)
		}
		rawConf = sb.String()
	}

	cfg, err := ParseWGConfig(rawConf)
	if err != nil {
		log.Fatalf("invalid WireGuard config: %v", err)
	}

	bootstrapDNS := parseDNSList(*bootstrapDNSFlag)

	tunnel, err := StartWGTunnel(cfg, bootstrapDNS, *verbose)
	if err != nil {
		log.Fatalf("failed to start WireGuard tunnel: %v", err)
	}
	defer tunnel.Close()

	authB64 := os.Getenv("WG_PROXY_AUTH")
	proxy, err := NewHTTPProxy(*listenAddr, tunnel, authB64, *verbose)
	if err != nil {
		log.Fatalf("failed to start local HTTP proxy: %v", err)
	}
	defer proxy.Close()

	// Signal readiness to parent Android process via stdout.
	fmt.Fprintf(os.Stdout, "READY %s\n", proxy.Addr())
	_ = os.Stdout.Sync()

	sigCh := make(chan os.Signal, 2)
	signal.Notify(sigCh, syscall.SIGINT, syscall.SIGTERM)

	stopCh := make(chan string, 1)

	// When the parent keeps stdin open after ---END-CONF---, listen for live control commands:
	//   REBIND [dns1,dns2,...]  -> re-open UDP sockets + re-resolve endpoint on Wi-Fi <-> 5G switch
	//   STOP                    -> graceful shutdown
	//   EOF (parent died)       -> graceful shutdown (prevents orphaned background processes)
	if keepControlPipe && stdinScanner != nil {
		go func() {
			for stdinScanner.Scan() {
				line := strings.TrimSpace(stdinScanner.Text())
				if line == "" {
					continue
				}
				upper := strings.ToUpper(line)
				switch {
				case upper == "STOP":
					stopCh <- "control STOP"
					return
				case upper == "REBIND" || strings.HasPrefix(upper, "REBIND "):
					var newDNS []string
					if len(line) > len("REBIND") {
						newDNS = parseDNSList(line[len("REBIND"):])
					}
					if err := tunnel.Rebind(newDNS); err != nil {
						log.Printf("REBIND failed: %v", err)
					} else {
						proxy.CloseIdleConnections()
					}
				}
			}
			stopCh <- "parent stdin closed"
		}()
	}

	errCh := make(chan error, 1)
	go func() {
		errCh <- proxy.Serve()
	}()

	select {
	case sig := <-sigCh:
		log.Printf("received signal %v, shutting down", sig)
	case reason := <-stopCh:
		log.Printf("stopping (%s)", reason)
	case err := <-errCh:
		if err != nil {
			log.Printf("proxy server exited with error: %v", err)
			os.Exit(1)
		}
	}
}

func parseDNSList(raw string) []string {
	var out []string
	for _, s := range strings.Split(raw, ",") {
		if s = strings.TrimSpace(s); s != "" {
			out = append(out, s)
		}
	}
	return out
}

// initLocalTimezone configures Go's time.Local from the Android host environment.
// On Android, CGO_ENABLED=0 Linux binaries cannot read /etc/localtime, so Go otherwise
// defaults to UTC; passing WG_TZ_OFFSET_SEC aligns all wireguard-go and proxy logs with device time.
func initLocalTimezone() {
	raw := strings.TrimSpace(os.Getenv("WG_TZ_OFFSET_SEC"))
	if raw == "" {
		return
	}
	offsetSec, err := strconv.Atoi(raw)
	if err != nil || offsetSec < -14*3600 || offsetSec > 14*3600 {
		return
	}
	name := strings.TrimSpace(os.Getenv("WG_TZ_NAME"))
	if name == "" {
		name = "LOCAL"
	}
	time.Local = time.FixedZone(name, offsetSec)
}
