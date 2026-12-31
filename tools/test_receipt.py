"""Report only pass counts. Do not publish test output, logs or fixture data."""
from pathlib import Path
import xml.etree.ElementTree as ET

minimum = {"ChoiceTest": 6, "CheckpointTest": 6, "MeterTest": 4, "NotebookTest": 15, "PipelineTest": 7, "PrivacyTest": 3}
total = 0
for path in sorted(Path("app/build/test-results/testDebugUnitTest").glob("TEST-*.xml")):
    suite = ET.parse(path).getroot()
    name = suite.attrib["name"].split(".")[-1]
    count = int(suite.attrib["tests"])
    if count < minimum.pop(name, 1) or any(int(suite.attrib[k]) for k in ("errors", "failures", "skipped")):
        raise SystemExit(f"Incomplete or failing suite: {name}")
    if name == "CheckpointTest":
        expected = {stage + failure for stage in ("first", "recording", "editing")
                    for failure in ("Refused", "Thrown")}
        if not expected.issubset({case.attrib["name"] for case in suite.findall("testcase")}):
            raise SystemExit("Missing checkpoint regression case")
    total += count
    print(name, count, "passed")
if minimum:
    raise SystemExit(f"Missing suites: {sorted(minimum)}")
print("Gradle :app:testDebugUnitTest", total, "passed, zero failures, errors or skips")
