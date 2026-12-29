//go:build android

package tailnet

/*
#include <errno.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <unistd.h>

static int taildots_getifaddrs(struct ifaddrs **out, int *errp) {
	if (getifaddrs(out) == 0) {
		return 0;
	}
	errp[0] = errno;
	return -1;
}

static int taildots_ifaddr_ip(struct ifaddrs *ifa, unsigned char *addr, unsigned char *mask) {
	if (ifa == NULL || ifa->ifa_addr == NULL || ifa->ifa_netmask == NULL) {
		return 0;
	}
	switch (ifa->ifa_addr->sa_family) {
	case AF_INET: {
		struct sockaddr_in *sin = (struct sockaddr_in *)ifa->ifa_addr;
		struct sockaddr_in *sinm = (struct sockaddr_in *)ifa->ifa_netmask;
		memcpy(addr, &sin->sin_addr, 4);
		memcpy(mask, &sinm->sin_addr, 4);
		return 4;
	}
	case AF_INET6: {
		struct sockaddr_in6 *sin6 = (struct sockaddr_in6 *)ifa->ifa_addr;
		struct sockaddr_in6 *sin6m = (struct sockaddr_in6 *)ifa->ifa_netmask;
		memcpy(addr, &sin6->sin6_addr, 16);
		memcpy(mask, &sin6m->sin6_addr, 16);
		return 6;
	}
	default:
		return 0;
	}
}

static unsigned int taildots_ifmtu(const char *name) {
	int s = socket(AF_INET, SOCK_DGRAM, 0);
	if (s < 0) {
		return 0;
	}
	struct ifreq ifr;
	memset(&ifr, 0, sizeof(ifr));
	strncpy(ifr.ifr_name, name, IFNAMSIZ - 1);
	unsigned int mtu = 0;
	if (ioctl(s, SIOCGIFMTU, &ifr) == 0) {
		mtu = (unsigned int)ifr.ifr_mtu;
	}
	close(s);
	return mtu;
}
*/
import "C"

import (
	"fmt"
	"net"
	"syscall"

	"github.com/sagernet/tailscale/net/netmon"
	"golang.org/x/sys/unix"
)

func init() {
	netmon.RegisterInterfaceGetter(androidInterfaces)
}

func androidInterfaces() ([]netmon.Interface, error) {
	var raw *C.struct_ifaddrs
	var errno C.int
	if C.taildots_getifaddrs(&raw, &errno) != 0 {
		return nil, fmt.Errorf("getifaddrs: %w", syscall.Errno(errno))
	}
	defer C.freeifaddrs(raw)

	var order []string
	byName := make(map[string]*netmon.Interface)
	for ifa := raw; ifa != nil; ifa = ifa.ifa_next {
		name := C.GoString(ifa.ifa_name)
		if name == "" {
			continue
		}
		entry, ok := byName[name]
		if !ok {
			entry = &netmon.Interface{
				Interface: &net.Interface{
					Index: int(C.if_nametoindex(ifa.ifa_name)),
					MTU:   int(C.taildots_ifmtu(ifa.ifa_name)),
					Name:  name,
					Flags: androidInterfaceFlags(uint32(ifa.ifa_flags)),
				},
				AltAddrs: make([]net.Addr, 0),
			}
			byName[name] = entry
			order = append(order, name)
		}
		var ipBuf, maskBuf [16]C.uchar
		n := int(C.taildots_ifaddr_ip(ifa, &ipBuf[0], &maskBuf[0]))
		if n == 0 {
			continue
		}
		ip := make(net.IP, n)
		mask := make(net.IPMask, n)
		for i := 0; i < n; i++ {
			ip[i] = byte(ipBuf[i])
			mask[i] = byte(maskBuf[i])
		}
		entry.AltAddrs = append(entry.AltAddrs, &net.IPNet{IP: ip, Mask: mask})
	}
	out := make([]netmon.Interface, 0, len(order))
	for _, name := range order {
		out = append(out, *byName[name])
	}
	return out, nil
}

func androidInterfaceFlags(raw uint32) net.Flags {
	var flags net.Flags
	if raw&unix.IFF_UP != 0 {
		flags |= net.FlagUp
	}
	if raw&unix.IFF_BROADCAST != 0 {
		flags |= net.FlagBroadcast
	}
	if raw&unix.IFF_LOOPBACK != 0 {
		flags |= net.FlagLoopback
	}
	if raw&unix.IFF_POINTOPOINT != 0 {
		flags |= net.FlagPointToPoint
	}
	if raw&unix.IFF_MULTICAST != 0 {
		flags |= net.FlagMulticast
	}
	if raw&unix.IFF_RUNNING != 0 {
		flags |= net.FlagRunning
	}
	return flags
}
