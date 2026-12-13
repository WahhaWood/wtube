"""Report actual extractor coverage, including tests skipped by bot checks."""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def summarize(directory):
    tests = {}
    for path in directory.glob("TEST-*.ExtractorSmokeTest.xml"):
        for case in ET.parse(path).iter("testcase"):
            status = "passed"
            if case.find("skipped") is not None:
                status = "skipped"
            elif case.find("failure") is not None or case.find("error") is not None:
                status = "failed"
            tests[case.attrib["name"].split("(")[0]] = status

    print("### Extractor coverage")
    for test, status in sorted(tests.items()):
        print(f"- {test} — {status}")
    required = ("streamInfoHasDashableVideoAndAudio", "streamUrlServesRangeRequests")
    if not all(tests.get(test) == "passed" for test in required):
        print("**Playback unverified** — missing stream or byte-range evidence.")
        return 1
    print("Stream extraction and byte ranges verified. Device playback was not run.")
    return 0


if __name__ == "__main__":
    sys.exit(summarize(Path(sys.argv[1])))
