package main

import (
	"fmt"
	"os"

	"github.com/blacktop/ipsw/pkg/aea"
)

func main() {
	if len(os.Args) != 3 {
		panic("usage: ios_ipsw_aea_decrypt input.dmg.aea output-dir")
	}
	out, err := aea.Decrypt(&aea.DecryptConfig{Input: os.Args[1], Output: os.Args[2]})
	if err != nil {
		panic(err)
	}
	fmt.Println(out)
}
