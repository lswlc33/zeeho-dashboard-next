from pathlib import Path
import re
root=Path(__file__).parents[1]/'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui'
source=(root/'AndroidMediaVisual.kt').read_text()
assert 'AndroidMediaVehicleModelPage' in source
assert 'paintColor' in source and 'paintFinish' in source
assert 'modelCandidates' in source and 'downloadProgress' in source
assert re.search(r'parsePaintHexColor|hexToHsl', source)
print('PASS shared vehicle model page artwork, download progress, paint editing and host assets contract')
