#!/usr/bin/env python3
"""Run ./gradlew with bounded retries only for transient dependency/network failures."""
import re
import subprocess
import sys
import time

NON_RETRYABLE_RE = re.compile(
    r'(?:'
    r'> Task :[^\n]*(?:test|lint|connected|check|compile|ksp|kapt)[^\n]* FAILED'
    r'|VerificationException:'
    r'|There were failing tests'
    r'|Compilation failed'
    r'|error:\s+cannot find symbol'
    r'|Received status code (?:400|401|403|404)\b'
    r')',
    re.I,
)

DEPENDENCY_ERROR_RE = re.compile(
    r'(?:'
    r'Could not resolve'
    r'|Could not get resource'
    r'|Could not download'
    r'|HttpRequestException'
    r'|HttpErrorStatusCodeException'
    r'|ModuleVersionResolveException'
    r')',
    re.I,
)

TRANSIENT_CAUSE_RE = re.compile(
    r'(?:'
    r'Received status code (?:429|500|502|503|504)\b'
    r'|Too Many Requests'
    r'|Connection reset'
    r'|Read timed out'
    r'|Connect timed out'
    r'|UnknownHostException'
    r'|SocketTimeoutException'
    r'|NoHttpResponseException'
    r')',
    re.I,
)


def is_transient_dependency_failure(output):
    if not output:
        return False
    if NON_RETRYABLE_RE.search(output):
        return False
    return bool(DEPENDENCY_ERROR_RE.search(output) and TRANSIENT_CAUSE_RE.search(output))


def run_gradle(args, max_attempts=3, retry_delay=15):
    command = ['./gradlew', *args]
    for attempt in range(1, max_attempts + 1):
        captured = []
        proc = subprocess.Popen(
            command,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            errors='replace',
        )
        assert proc.stdout is not None
        for line in proc.stdout:
            sys.stdout.write(line)
            sys.stdout.flush()
            captured.append(line)
        status = proc.wait()
        if status == 0:
            return 0
        output = ''.join(captured)
        if attempt < max_attempts and is_transient_dependency_failure(output):
            print(
                f'Transient Gradle dependency/network failure on attempt {attempt}; '
                f'retrying in {retry_delay}s...',
                file=sys.stderr,
                flush=True,
            )
            time.sleep(retry_delay)
            continue
        return status
    return 1


def main(argv=None):
    args = sys.argv[1:] if argv is None else list(argv)
    if not args:
        print('Usage: gradle_retry.py <gradlew-args...>', file=sys.stderr)
        return 2
    return run_gradle(args)


if __name__ == '__main__':
    raise SystemExit(main())
