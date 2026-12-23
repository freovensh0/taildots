package cli

import (
	"fmt"
	"strings"
)

type parsedArgs struct {
	Positionals []string
	Values      map[string][]string
	Bools       map[string]bool
	Set         map[string]bool
}

func parseFlags(args []string, valueFlags, boolFlags []string) (*parsedArgs, error) {
	valueSet := map[string]bool{}
	boolSet := map[string]bool{}
	for _, f := range valueFlags {
		valueSet[f] = true
	}
	for _, f := range boolFlags {
		boolSet[f] = true
	}
	out := &parsedArgs{Values: map[string][]string{}, Bools: map[string]bool{}, Set: map[string]bool{}}
	end := false
	for i := 0; i < len(args); i++ {
		arg := args[i]
		if end {
			out.Positionals = append(out.Positionals, arg)
			continue
		}
		if arg == "--" {
			end = true
			continue
		}
		if arg == "-h" {
			arg = "--help"
		}
		if !strings.HasPrefix(arg, "--") {
			if strings.HasPrefix(arg, "-") && len(arg) > 1 {
				if strings.HasPrefix(arg, "-") {
					return nil, fmt.Errorf("unknown flag %q", arg)
				}
			}
			out.Positionals = append(out.Positionals, arg)
			continue
		}
		name := strings.TrimPrefix(arg, "--")
		value := ""
		hasValue := false
		if idx := strings.IndexByte(name, '='); idx >= 0 {
			value = name[idx+1:]
			name = name[:idx]
			hasValue = true
		}
		if boolSet[name] {
			if hasValue {
				switch strings.ToLower(value) {
				case "true", "1", "yes":
					out.Bools[name] = true
				case "false", "0", "no":
					out.Bools[name] = false
				default:
					return nil, fmt.Errorf("invalid value for --%s: %q", name, value)
				}
			} else {
				out.Bools[name] = true
			}
			out.Set[name] = true
			continue
		}
		if valueSet[name] {
			if !hasValue {
				if i+1 >= len(args) {
					return nil, fmt.Errorf("flag --%s requires a value", name)
				}
				i++
				value = args[i]
			}
			out.Values[name] = append(out.Values[name], value)
			out.Set[name] = true
			continue
		}
		return nil, fmt.Errorf("unknown flag --%s", name)
	}
	return out, nil
}

func (p *parsedArgs) value(name string) string {
	if vals := p.Values[name]; len(vals) > 0 {
		return vals[len(vals)-1]
	}
	return ""
}

func (p *parsedArgs) values(name string) []string {
	return p.Values[name]
}

func (p *parsedArgs) has(name string) bool { return p.Set[name] }
