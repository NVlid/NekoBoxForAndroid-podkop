package libcore

import (
	"crypto/x509"
	"log"
	"os"
	"strings"
	"sync"
)

var installRootCAs sync.Once

func updateRootCACerts(pem []byte) {
	installRootCAs.Do(func() {
		roots, err := x509.SystemCertPool()
		if err != nil {
			log.Printf("failed to load system certificates: %v", err)
			return
		}
		if !roots.AppendCertsFromPEM(pem) {
			log.Println("failed to append certificates from pem")
			return
		}
		// Make Go use the combined pool even when system roots are available.
		godebug := strings.Trim(os.Getenv("GODEBUG")+",x509usefallbackroots=1", ",")
		if err := os.Setenv("GODEBUG", godebug); err != nil {
			log.Printf("failed to enable the combined certificate pool: %v", err)
			return
		}
		x509.SetFallbackRoots(roots)
		log.Println("external ca.pem was loaded")
	})
}
