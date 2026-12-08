#!/usr/bin/env python3
"""Ask again for a pinned download that was refused with HTTP 429 or 5xx.

scripts/build.py and scripts/internal/fetch-resolver.py download three files
from Maven Central and check each against a pinned checksum. A 429 or a 5xx
answer says "not now": the same request a little later returns the same bytes,
and the checksum is checked whichever request delivered them. Those answers,
and only those, are asked again after a pause, a few times. Every other
failure is raised at once, as before: another 4xx means the pinned address is
wrong, wrong bytes stay wrong, and a machine without a network should hear so
immediately.

This is for these downloads only. A gate that fails is never run again
(AGENTS.md: "never add retries").
"""
import datetime
import email.utils
import os
import random
import time
import urllib.error
import urllib.parse

PAUSES = (5, 15, 45)  # seconds before the second, third and fourth request
LONGEST_WAIT = 120    # seconds; a server that asks for more is not asked again


def report(message):
    """One line on standard output; in GitHub Actions a warning on the run, so a refused download is not buried in a log.

    The text holds what a server wrote in its status line, which standard output
    may be unable to encode: everything outside ASCII is written as an escape.
    """
    message = message.encode('ascii', 'backslashreplace').decode('ascii')
    if os.environ.get('GITHUB_ACTIONS') == 'true':
        message = '::warning title=Pinned build download refused::' + (
            message.replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A'))
    print(message, flush=True)


def asked_wait(headers):
    """The seconds a Retry-After header asks for, as a number or an HTTP date; None without a usable one."""
    value = headers.get('Retry-After') if headers is not None else None
    if value is None:
        return None
    value = value.strip()
    if value.isascii() and value.isdigit():
        # Ten digits or more are over thirty years whatever they are; a number
        # with thousands of digits could not even be converted.
        return int(value) if len(value) < 10 else 10 ** 9
    try:
        when = email.utils.parsedate_to_datetime(value)
        if when.tzinfo is None:
            when = when.replace(tzinfo=datetime.timezone.utc)
        return max(0.0, when.timestamp() - time.time())
    except (TypeError, ValueError, OverflowError):
        return None


def with_retries(download, pauses=PAUSES, sleep=time.sleep, jitter=random.random, report=report):
    """download(), called again after a pause for each HTTP 429 or 5xx answer, len(pauses) more times at most.

    The pause is the server's Retry-After when it sends one, otherwise the next
    of `pauses`, and up to half as long again, so that jobs refused together do
    not all come back together. The last request's failure is the caller's.
    """
    for number, pause in enumerate(pauses, start=1):
        try:
            return download()
        except urllib.error.HTTPError as error:
            if error.code != 429 and not 500 <= error.code <= 599:
                raise
            address = urllib.parse.urlsplit(error.filename or '')
            what = f'{address.hostname or "The server"} answered HTTP {error.code} ({error.reason})'
            name = address.path.rsplit('/', 1)[-1]
            if name:
                what += ' for ' + name
            asked = asked_wait(error.headers)
            if asked is not None and asked > LONGEST_WAIT:
                report(f'{what} and asks for at least {asked:.0f} s, longer than the build waits ({LONGEST_WAIT} s): not asked again.')
                raise
            wait = max(pause if asked is None else asked, 1) * (1 + jitter() / 2)
            report(f'{what}; request {number + 1} of {len(pauses) + 1} in {wait:.0f} s.')
            error.close()
            sleep(wait)
    return download()
