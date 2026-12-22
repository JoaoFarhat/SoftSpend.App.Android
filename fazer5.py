import json
D = 'app/schemas/br.com.softspend.app.models.SoftSpendDatabase/'
raw = open('main4.tmp', encoding='utf-8').read()
o = json.loads(raw)
rt = json.dumps(o, indent=2, ensure_ascii=False)
print('roundtrip igual:', rt.strip() == raw.strip())
ours = json.load(open('our4.tmp', encoding='utf-8'))
H = '00000000000000000000000000000005'
db = o['database']
od = ours['database']
db['version'] = 5
old = db['identityHash']
db['identityHash'] = H
ot = {e['tableName']: e for e in od['entities']}
for e in db['entities']:
    t = ot[e['tableName']]
    if e['tableName'] in ('ciclo', 'gasto'):
        e['createSql'] = t['createSql']
        names = {f['columnName'] for f in e['fields']}
        for f in t['fields']:
            if f['columnName'] not in names:
                e['fields'].append(f)
db['setupQueries'] = [q.replace(old, H) for q in db['setupQueries']]
open(D + '5.json', 'w', encoding='utf-8', newline='\n').write(json.dumps(o, indent=2, ensure_ascii=False) + '\n')
open(D + '4.json', 'w', encoding='utf-8', newline='\n').write(raw)
