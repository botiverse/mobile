#!/usr/bin/env python3
from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path

PINNED_REVISION = "0c1a96d24467b2bce8028338f04b1ac9ca4c0e70"

REMOTE_OLD = """\t\tFetcher: &ranger.HTTPRanger{\n\t\t\tURL:       url,\n\t\t\tUserAgent: utils.RandomAgent(),\n\t\t\tClient:    client,\n\t\t},"""
REMOTE_NEW = """\t\tFetcher: &ranger.HTTPRanger{\n\t\t\tURL:                            url,\n\t\t\tUserAgent:                      utils.RandomAgent(),\n\t\t\tClient:                         client,\n\t\t\tDisableAcceptRangesHeaderCheck: true,\n\t\t},"""
AGENT_OLD = """\t\"math/rand\"\n"""
AGENT_RETURN_OLD = "\treturn userAgents[rand.Int()%len(userAgents)]"
AGENT_RETURN_NEW = "\treturn userAgents[0]"


class CliError(RuntimeError):
    pass


def replace_once(text: str, old: str, new: str, label: str) -> str:
    count = text.count(old)
    if count != 1:
        raise CliError(f"expected exactly one {label}, found {count}; revalidate this ipsw revision")
    return text.replace(old, new, 1)


def apply_replacements(source: Path, *, write: bool) -> list[Path]:
    remote_path = source / "internal" / "download" / "remote.go"
    agent_path = source / "internal" / "utils" / "utils.go"
    remote = replace_once(remote_path.read_text(), REMOTE_OLD, REMOTE_NEW, "remote HTTP ranger block")
    agent = agent_path.read_text()
    agent = replace_once(agent, AGENT_OLD, "", "math/rand import")
    agent = replace_once(agent, AGENT_RETURN_OLD, AGENT_RETURN_NEW, "random user-agent return")
    if write:
        remote_path.write_text(remote)
        agent_path.write_text(agent)
    return [remote_path, agent_path]


def git_output(source: Path, *args: str) -> str:
    result = subprocess.run(
        ["git", "-C", str(source), *args], text=True, capture_output=True, check=False
    )
    if result.returncode != 0:
        raise CliError(result.stderr.strip() or "git command failed")
    return result.stdout.strip()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=f"Apply the validated Apple CDN compatibility changes to ipsw {PINNED_REVISION}."
    )
    parser.add_argument("source", type=Path, help="clean ipsw source checkout")
    parser.add_argument("--check", action="store_true", help="validate replacements without writing")
    args = parser.parse_args(argv)
    source = args.source.resolve()
    try:
        revision = git_output(source, "rev-parse", "HEAD")
        if revision != PINNED_REVISION:
            raise CliError(f"expected ipsw {PINNED_REVISION}, got {revision}")
        if git_output(source, "status", "--porcelain"):
            raise CliError("ipsw source checkout must be clean; use a disposable clone")
        changed = apply_replacements(source, write=not args.check)
        if not args.check:
            git_output(source, "diff", "--check")
        for path in changed:
            print(f"{'validated' if args.check else 'updated'}: {path}")
        return 0
    except (CliError, OSError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
