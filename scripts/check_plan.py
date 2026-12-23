#!/usr/bin/env python3
"""Plan-first gate for a single project.

Default mode checks the pending change before a commit. `--finish <feature>`
verifies a feature is ready to be marked Done. `--release vX.Y.Z` verifies a
release is complete before an explicit tag or release request is carried out.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from functools import lru_cache
from pathlib import Path

EMOJI_RANGES = (
    (0x1F000, 0x1FAFF),
    (0x2600, 0x27BF),
    (0x2B00, 0x2BFF),
    (0x1F1E6, 0x1F1FF),
)
CODE_EXTENSIONS = {
    ".py", ".js", ".jsx", ".ts", ".tsx", ".go", ".rs", ".java", ".kt",
    ".rb", ".php", ".c", ".cc", ".cpp", ".h", ".hpp", ".cs", ".swift",
    ".scala", ".sh", ".bash", ".sql",
}
COMMENT_PREFIX = re.compile(r"^\s*(//+|#|/\*|\*)")
CODE_SIGNAL = re.compile(
    r"(;|\{|\}|\(|\)|==|!=|<=|>=|\+=|-=|\bdef\s|\bclass\s|\breturn\s|"
    r"\bimport\s|\bfunction\s|\bconst\s|\blet\s|\bvar\s|\bprint\(|"
    r"\bconsole\.|\bif\s*\(|\bfor\s*\(|\bSELECT\s|\bINSERT\s)"
)
TODO_MARKER = re.compile(r"\b(TODO|FIXME|XXX|HACK)\b")
COMMIT_TYPES = "feat|fix|docs|refactor|perf|test|build|ci|chore|revert"
COMMIT_RE = re.compile(rf"^({COMMIT_TYPES})(\([a-z0-9._/-]+\))?!?: \S.*$")
VERSION_RE = re.compile(r"^v?(\d+)\.(\d+)\.(\d+)$")
STATUS_APPROVED = {"approved", "in progress", "in-progress", "done"}
STATUS_DONE = "done"

SECTION_CHECKS = (
    ("Purpose and out of scope", lambda title: "purpose" in title),
    ("Technical decisions", lambda title: "technical decisions" in title),
    ("Surfaces, flows and states", lambda title: "surfaces" in title),
    ("Error and edge cases", lambda title: "error" in title),
    ("Files and modules", lambda title: "files and modules" in title),
    ("Done criteria", lambda title: "done criteria" in title),
)

DEFAULT_BANNED_PATHS = (
    "**/build/**",
    "**/dist/**",
    "**/node_modules/**",
    "*.apk",
    "*.aab",
    "*.jar",
    "*.class",
    "*.pyc",
    "**/__pycache__/**",
)

DEFAULT_CONFIG = {
    "project": "",
    "version": {"file": "", "pattern": ""},
    "sourceRoots": [],
    "sharedPaths": [],
    "bannedPaths": list(DEFAULT_BANNED_PATHS),
    "docs": {
        "plan": "docs/plan.md",
        "features": "docs/features",
        "releases": "docs/releases",
        "readme": "README.md",
        "agents": "AGENTS.md",
    },
    "commands": {"test": "", "build": ""},
}


def git(root: Path, *args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["git", *args], cwd=root, capture_output=True, text=True, check=False
    )


def has_head(root: Path) -> bool:
    return git(root, "rev-parse", "--verify", "HEAD").returncode == 0


def load_config(root: Path, errors: list[str]) -> dict:
    path = root / ".plan.json"
    if not path.is_file():
        errors.append(".plan.json is missing")
        return json.loads(json.dumps(DEFAULT_CONFIG))
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        errors.append(f".plan.json is not valid JSON: {exc}")
        return json.loads(json.dumps(DEFAULT_CONFIG))
    config = json.loads(json.dumps(DEFAULT_CONFIG))
    for key in ("project", "sourceRoots", "sharedPaths", "bannedPaths"):
        if key in raw:
            config[key] = raw[key]
    for key in ("version", "docs", "commands"):
        if isinstance(raw.get(key), dict):
            config[key].update(raw[key])
    if not config.get("bannedPaths"):
        config["bannedPaths"] = list(DEFAULT_BANNED_PATHS)
    return config


def is_emoji(char: str) -> bool:
    code = ord(char)
    return any(start <= code <= end for start, end in EMOJI_RANGES) or code in (
        0xFE0F,
        0x20E3,
    )


def find_emoji(text: str) -> list[str]:
    return sorted({char for char in text if is_emoji(char)})


def strip_dot_slash(value: str) -> str:
    value = value.replace("\\", "/")
    while value.startswith("./"):
        value = value[2:]
    return value


@lru_cache(maxsize=512)
def compile_glob(pattern: str) -> re.Pattern[str]:
    pattern = strip_dot_slash(pattern.strip())
    if pattern.endswith("/"):
        pattern += "**"
    out = []
    index = 0
    while index < len(pattern):
        char = pattern[index]
        if char == "*":
            if pattern[index:index + 2] == "**":
                if pattern[index:index + 3] == "**/":
                    out.append("(?:.*/)?")
                    index += 3
                else:
                    out.append(".*")
                    index += 2
                continue
            out.append("[^/]*")
        elif char == "?":
            out.append("[^/]")
        else:
            out.append(re.escape(char))
        index += 1
    return re.compile("^" + "".join(out) + "$")


def path_matches(path: str, pattern: str) -> bool:
    path = strip_dot_slash(path)
    pattern = pattern.strip().strip("`")
    if not pattern:
        return False
    regex = compile_glob(pattern)
    if "/" not in strip_dot_slash(pattern):
        return bool(regex.match(path.rsplit("/", 1)[-1]))
    return bool(regex.match(path))


def in_root(path: str, root_dir: str) -> bool:
    root_dir = root_dir.strip().strip("/")
    if root_dir in ("", "."):
        return True
    return path == root_dir or path.startswith(root_dir + "/")


def parse_front_matter(text: str) -> tuple[dict[str, str], str]:
    lines = text.splitlines()
    if not lines or lines[0].strip() != "---":
        return {}, text
    meta: dict[str, str] = {}
    end = None
    for index in range(1, len(lines)):
        if lines[index].strip() == "---":
            end = index
            break
        if ":" in lines[index]:
            key, value = lines[index].split(":", 1)
            meta[key.strip()] = value.strip().strip("\"'")
    if end is None:
        return {}, text
    return meta, "\n".join(lines[end + 1:])


def parse_sections(body: str) -> list[tuple[str, list[str]]]:
    sections: list[tuple[str, list[str]]] = []
    current: tuple[str, list[str]] | None = None
    for line in body.splitlines():
        match = re.match(r"^##\s+(.*)$", line)
        if match:
            if current is not None:
                sections.append(current)
            current = (match.group(1).strip().lower(), [])
        elif current is not None:
            current[1].append(line)
    if current is not None:
        sections.append(current)
    return sections


def section_text(sections: list[tuple[str, list[str]]], needle: str) -> str | None:
    for title, lines in sections:
        if needle in title:
            return "\n".join(lines)
    return None


def section_is_empty(text: str | None) -> bool:
    if text is None:
        return True
    return not any(line.strip() for line in text.splitlines())


def file_patterns(sections: list[tuple[str, list[str]]]) -> list[str]:
    text = section_text(sections, "files and modules")
    if text is None:
        return []
    bullets = [re.findall(r"`([^`]+)`", line) for line in text.splitlines() if re.match(r"^\s*-\s+", line)]
    patterns = [token for group in bullets for token in group]
    if patterns:
        return patterns
    return re.findall(r"`([^`]+)`", text)


def changed_files(root: Path) -> dict[str, str]:
    result = git(root, "status", "--porcelain=v1", "-z", "--untracked-files=all")
    if result.returncode != 0:
        return {}
    tokens = result.stdout.split("\0")
    changed: dict[str, str] = {}
    index = 0
    while index < len(tokens):
        entry = tokens[index]
        if not entry:
            index += 1
            continue
        code = entry[:2]
        path = entry[3:]
        if code == "??":
            status = "?"
        elif "R" in code or "C" in code:
            status = "M"
            index += 1
        elif "D" in code:
            status = "D"
        elif "A" in code:
            status = "A"
        else:
            status = "M"
        changed[path] = status
        index += 1
    return changed


def untracked_files(root: Path) -> list[str]:
    result = git(root, "ls-files", "--others", "--exclude-standard", "-z")
    if result.returncode != 0:
        return []
    return [item for item in result.stdout.split("\0") if item]


def added_lines(root: Path) -> dict[str, list[str]]:
    added: dict[str, list[str]] = {}
    if has_head(root):
        diff = git(root, "diff", "HEAD", "--unified=0", "--no-color", "--no-ext-diff", "--", ".")
        current: str | None = None
        for line in diff.stdout.splitlines():
            if line.startswith("+++ "):
                target = line[4:].strip()
                if target == "/dev/null":
                    current = None
                    continue
                current = target[2:] if target.startswith("b/") else target
            elif line.startswith("+") and not line.startswith("+++") and current:
                added.setdefault(current, []).append(line[1:])
    for path in untracked_files(root):
        try:
            text = (root / path).read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            continue
        added.setdefault(path, []).extend(text.splitlines())
    return added


def read_version(root: Path, config: dict, ref: str | None = None) -> tuple[str | None, str | None]:
    spec = config.get("version", {})
    file_rel = str(spec.get("file", "")).strip()
    pattern = str(spec.get("pattern", "")).strip()
    if not file_rel or not pattern:
        return None, "version.file and version.pattern must be set in .plan.json"
    if ref:
        result = git(root, "show", f"{ref}:{file_rel}")
        if result.returncode != 0:
            return None, None
        text = result.stdout
    else:
        path = root / file_rel
        if not path.is_file():
            return None, f"version file not found: {file_rel}"
        text = path.read_text(encoding="utf-8")
    match = re.search(pattern, text)
    if not match:
        return None, f"version pattern did not match {file_rel}"
    return match.group(1), None


def normalize_release(value: str) -> str:
    value = value.strip().lower()
    return value[1:] if value.startswith("v") else value


def semver_tuple(value: str) -> tuple[int, int, int] | None:
    match = VERSION_RE.match(value.strip())
    if not match:
        return None
    return int(match.group(1)), int(match.group(2)), int(match.group(3))


def load_features(root: Path, config: dict) -> list[dict]:
    features_dir = root / config["docs"]["features"]
    features: list[dict] = []
    if not features_dir.is_dir():
        return features
    for path in sorted(features_dir.glob("*.md")):
        if path.name.startswith("_"):
            continue
        text = path.read_text(encoding="utf-8")
        meta, body = parse_front_matter(text)
        features.append(
            {
                "slug": meta.get("feature") or path.stem,
                "path": f"{config['docs']['features'].rstrip('/')}/{path.name}",
                "release": meta.get("release", ""),
                "status": meta.get("status", "").strip(),
                "sections": parse_sections(body),
            }
        )
    return features


def check_message(message: str, errors: list[str]) -> None:
    stripped = message.strip()
    if not stripped:
        errors.append("commit message is empty")
        return
    subject = stripped.splitlines()[0].strip()
    if len(subject) > 72:
        errors.append(f"commit subject is {len(subject)} characters; maximum is 72")
    if not COMMIT_RE.match(subject):
        errors.append(
            "commit subject must match: type(scope): imperative summary "
            f"(lowercase type from {COMMIT_TYPES}, no trailing period)"
        )
    if subject.endswith("."):
        errors.append("commit subject must not end with a period")
    found = find_emoji(subject)
    if found:
        errors.append(f"commit subject contains emoji: {' '.join(found)}")


def check_added_lines(root: Path, config: dict, errors: list[str]) -> None:
    added = added_lines(root)
    try:
        self_path = Path(__file__).resolve().relative_to(root).as_posix()
    except ValueError:
        self_path = None
    scanned = 0
    for path, lines in added.items():
        is_code = Path(path).suffix.lower() in CODE_EXTENSIONS
        trusted = path == self_path
        for content in lines:
            scanned += 1
            if trusted:
                continue
            found = find_emoji(content)
            if found:
                errors.append(f"{path}: emoji in added line: {' '.join(found)} -> {content.strip()[:80]}")
            if is_code:
                marker = TODO_MARKER.search(content)
                if marker:
                    errors.append(f"{path}: {marker.group(1)} marker in added line: {content.strip()[:80]}")
                if COMMENT_PREFIX.match(content) and CODE_SIGNAL.search(content):
                    if not re.match(r"^\s*#\s*(noqa|type:|pragma|ruff|pylint:)", content):
                        errors.append(f"{path}: possible commented-out code: {content.strip()[:80]}")
    print(f"Scanned {scanned} added line(s) in {len(added)} file(s).")


def check_required_files(root: Path, config: dict, errors: list[str]) -> None:
    for label, rel in (
        ("plan", config["docs"]["plan"]),
        ("README", config["docs"]["readme"]),
        ("AGENTS", config["docs"]["agents"]),
    ):
        if not (root / rel).is_file():
            errors.append(f"{label} file is missing: {rel}")


def check_banned_paths(config: dict, changed: dict[str, str], errors: list[str]) -> None:
    for path in changed:
        for pattern in config.get("bannedPaths", []):
            if path_matches(path, pattern):
                errors.append(f"banned output path in change: {path} (matches {pattern})")
                break


def check_source_coverage(root: Path, config: dict, changed: dict[str, str], errors: list[str]) -> None:
    source_roots = [str(item) for item in config.get("sourceRoots", [])]
    if not source_roots:
        return
    shared = [str(item) for item in config.get("sharedPaths", [])]
    features = load_features(root, config)
    approved = [feature for feature in features if feature["status"].lower() in STATUS_APPROVED]
    patterns: list[tuple[str, str]] = []
    for feature in approved:
        for pattern in file_patterns(feature["sections"]):
            patterns.append((pattern, feature["slug"]))
    for path, status in changed.items():
        if status == "D":
            continue
        if not any(in_root(path, source_root) for source_root in source_roots):
            continue
        if any(path_matches(path, pattern) for pattern in shared):
            continue
        if any(path_matches(path, pattern) for pattern, _ in patterns):
            continue
        errors.append(
            f"source file is not covered by an approved feature: {path} "
            "(add it to Files and modules of an approved feature and get user approval, "
            "or list it in sharedPaths)"
        )


def check_pending_version(root: Path, config: dict, errors: list[str]) -> None:
    current, error = read_version(root, config)
    if error:
        errors.append(error)
        return
    if current is None or not has_head(root):
        return
    previous, previous_error = read_version(root, config, "HEAD")
    if previous_error or previous is None or previous == current:
        return
    new_tuple = semver_tuple(current)
    old_tuple = semver_tuple(previous)
    if new_tuple is None:
        errors.append(f"version is not X.Y.Z: {current}")
        return
    if old_tuple is not None and new_tuple <= old_tuple:
        errors.append(f"version must increase: {previous} -> {current}")
    release_key = normalize_release(current)
    features = [
        feature for feature in load_features(root, config)
        if normalize_release(feature["release"]) == release_key
    ]
    if not features:
        errors.append(f"version changed to {current} but no feature doc targets release v{release_key}")
    else:
        unfinished = [feature["slug"] for feature in features if feature["status"].lower() != STATUS_DONE]
        if unfinished:
            errors.append(
                f"version changed to {current} before release v{release_key} is complete: "
                f"unfinished features: {', '.join(unfinished)}"
            )
    note = root / config["docs"]["releases"] / f"v{release_key}.md"
    if not note.is_file():
        errors.append(f"version changed to {current} but release notes are missing: {note.relative_to(root).as_posix()}")


def docs_touched(config: dict, changed: dict[str, str]) -> bool:
    docs = config["docs"]
    prefixes = (
        docs["plan"],
        docs["features"].rstrip("/") + "/",
        docs["releases"].rstrip("/") + "/",
        docs["readme"],
        docs["agents"],
    )
    for path in changed:
        for prefix in prefixes:
            if path == prefix or path.startswith(prefix):
                return True
    return False


def static_checks(root: Path, config: dict, message: str | None, errors: list[str], warnings: list[str]) -> None:
    check_required_files(root, config, errors)
    changed = changed_files(root)
    check_banned_paths(config, changed, errors)
    check_added_lines(root, config, errors)
    check_source_coverage(root, config, changed, errors)
    check_pending_version(root, config, errors)
    if message is not None:
        check_message(message, errors)
    source_roots = [str(item) for item in config.get("sourceRoots", [])]
    source_changed = any(
        status != "D" and any(in_root(path, source_root) for source_root in source_roots)
        for path, status in changed.items()
    )
    if source_changed and not docs_touched(config, changed):
        warnings.append("source files changed but no docs were touched yet; docs are required before --finish")


def run_command(label: str, command: str, root: Path, errors: list[str]) -> None:
    command = command.strip()
    if not command:
        errors.append(f"commands.{label} is not configured in .plan.json")
        return
    print(f"Running {label}: {command}")
    result = subprocess.run(command, shell=True, cwd=root, check=False)
    if result.returncode != 0:
        errors.append(f"{label} command failed with exit code {result.returncode}")


def validate_feature_doc(root: Path, config: dict, slug: str, errors: list[str]) -> tuple[dict | None, str]:
    feature_path = root / config["docs"]["features"] / f"{slug}.md"
    rel_path = f"{config['docs']['features'].rstrip('/')}/{slug}.md"
    if not feature_path.is_file():
        errors.append(f"feature doc is missing: {rel_path}")
        return None, rel_path
    content = feature_path.read_text(encoding="utf-8")
    meta, body = parse_front_matter(content)
    sections = parse_sections(body)
    feature = {
        "slug": meta.get("feature") or slug,
        "release": meta.get("release", ""),
        "status": meta.get("status", "").strip(),
        "sections": sections,
    }
    if feature["status"].lower() != STATUS_DONE:
        errors.append(f"feature {slug} status is '{feature['status'] or 'missing'}', expected Done")
    for label, matcher in SECTION_CHECKS:
        match = next(((title, lines) for title, lines in sections if matcher(title)), None)
        if match is None:
            errors.append(f"feature {slug}: missing section '{label}'")
        elif section_is_empty("\n".join(match[1])):
            errors.append(f"feature {slug}: section '{label}' is empty")
    done_text = section_text(sections, "done criteria") or ""
    checked = len(re.findall(r"^\s*-\s+\[[xX]\]", done_text, flags=re.MULTILINE))
    unchecked = len(re.findall(r"^\s*-\s+\[\s\]", done_text, flags=re.MULTILINE))
    if checked == 0:
        errors.append(f"feature {slug}: Done criteria has no checked item")
    if unchecked:
        errors.append(f"feature {slug}: Done criteria has {unchecked} unchecked item(s)")
    if not file_patterns(sections):
        errors.append(f"feature {slug}: Files and modules lists no backticked path or glob")
    return feature, rel_path


def finish_checks(root: Path, config: dict, slug: str, errors: list[str]) -> None:
    feature, feature_rel = validate_feature_doc(root, config, slug, errors)
    if feature is None:
        return
    release_key = normalize_release(feature["release"])
    if not release_key:
        errors.append(f"feature {slug}: release is not set in front matter")
    changed = changed_files(root)
    docs = config["docs"]
    release_rel = f"{docs['releases'].rstrip('/')}/v{release_key}.md"
    required_docs = (
        ("README", docs["readme"]),
        ("plan", docs["plan"]),
        ("feature doc", feature_rel),
        ("release notes", release_rel),
    )
    for label, rel in required_docs:
        if rel not in changed:
            errors.append(f"finish {slug}: {label} was not updated in this change: {rel}")
    if release_key and not (root / release_rel).is_file():
        errors.append(f"finish {slug}: release notes file is missing: {release_rel}")
    run_command("test", str(config["commands"].get("test", "")), root, errors)


def release_checks(root: Path, config: dict, tag: str, errors: list[str]) -> None:
    match = VERSION_RE.match(tag.strip())
    if not match:
        errors.append(f"release tag must look like vX.Y.Z: {tag}")
        return
    version = f"{match.group(1)}.{match.group(2)}.{match.group(3)}"
    canonical = f"v{version}"
    current, error = read_version(root, config)
    if error:
        errors.append(error)
    elif current is None or normalize_release(current) != version:
        errors.append(f"version file has {current}, expected {version} for release {canonical}")
    features = [
        feature for feature in load_features(root, config)
        if normalize_release(feature["release"]) == version
    ]
    if not features:
        errors.append(f"no feature doc targets release {canonical}")
    for feature in features:
        if feature["status"].lower() != STATUS_DONE:
            errors.append(f"feature {feature['slug']} is '{feature['status'] or 'missing'}', expected Done")
    note = root / config["docs"]["releases"] / f"{canonical}.md"
    if not note.is_file():
        errors.append(f"release notes are missing: {config['docs']['releases'].rstrip('/')}/{canonical}.md")
    else:
        _, body = parse_front_matter(note.read_text(encoding="utf-8"))
        content_lines = [
            line for line in body.splitlines()
            if line.strip() and not line.lstrip().startswith("#") and line.lstrip("-* ").strip()
        ]
        if not content_lines:
            errors.append(f"release notes have no content: {canonical}.md")
    tags_result = git(root, "tag", "--list")
    if tags_result.returncode == 0:
        tags = [line.strip() for line in tags_result.stdout.splitlines() if line.strip()]
        if canonical in tags:
            errors.append(f"tag {canonical} already exists")
        version_tags = [(semver_tuple(item), item) for item in tags if semver_tuple(item)]
        current_tuple = semver_tuple(version)
        for tuple_value, existing in version_tags:
            if current_tuple and tuple_value and tuple_value >= current_tuple:
                errors.append(f"version {version} is not greater than existing release tag {existing}")
    run_command("test", str(config["commands"].get("test", "")), root, errors)
    run_command("build", str(config["commands"].get("build", "")), root, errors)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--message", help="commit subject to validate")
    parser.add_argument("--message-file", help="file containing the commit message")
    parser.add_argument("--finish", metavar="FEATURE", help="verify a feature is ready to be Done")
    parser.add_argument("--release", metavar="TAG", help="verify release vX.Y.Z before tagging")
    args = parser.parse_args()

    root = Path.cwd().resolve()
    errors: list[str] = []
    warnings: list[str] = []

    if git(root, "rev-parse", "--is-inside-work-tree").returncode != 0:
        print("ERROR: not inside a git repository")
        return 1

    message = args.message
    if args.message_file:
        try:
            message = Path(args.message_file).read_text(encoding="utf-8")
        except OSError as exc:
            errors.append(f"cannot read message file: {exc}")

    config = load_config(root, errors)
    if not errors:
        static_checks(root, config, message, errors, warnings)
        if args.finish:
            finish_checks(root, config, args.finish, errors)
        if args.release:
            release_checks(root, config, args.release, errors)

    for warning in warnings:
        print(f"WARN  {warning}")
    for error in errors:
        print(f"ERROR {error}")
    if errors:
        print(f"FAILED: {len(errors)} error(s), {len(warnings)} warning(s)")
        return 1
    print(f"OK: 0 error(s), {len(warnings)} warning(s)")
    if args.release and not errors:
        version = args.release.strip().lstrip("v")
        print(f"Release gate passed for v{version}. Tag only after the user explicitly asks for this version.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
