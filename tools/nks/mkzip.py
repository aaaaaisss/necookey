import zipfile, os, sys, hashlib
def add(z, path, arc):
    zi = zipfile.ZipInfo(arc, (2020, 1, 1, 0, 0, 0)); zi.compress_type = zipfile.ZIP_DEFLATED
    with open(path, 'rb') as f: z.writestr(zi, f.read(), compresslevel=9)
names = ['meta.tsv', 'NOTICE.txt', 'lex.bin', 'o2c.lm', 'cc.lm', 'cls.lm']
with zipfile.ZipFile('nks1.zip', 'w') as z:
    for n in names: add(z, 'model/' + n, 'nks/' + n)
src = zipfile.ZipFile('/workspace/work/h56pkg/sumire_lm_h56.zip')
with zipfile.ZipFile('sumire_lm_h56_nks1.zip', 'w') as z:
    for info in src.infolist():
        zi = zipfile.ZipInfo(info.filename, (2020, 1, 1, 0, 0, 0)); zi.compress_type = zipfile.ZIP_DEFLATED
        z.writestr(zi, src.read(info.filename), compresslevel=9)
    for n in names: add(z, 'model/' + n, 'nks/' + n)
for f in ['nks1.zip', 'sumire_lm_h56_nks1.zip']:
    print(f, os.path.getsize(f), hashlib.sha256(open(f, 'rb').read()).hexdigest())
