import pathlib, re, shutil
H = pathlib.Path(__file__).parent
D = H.parent
old = D / 'versions' / 'clovis-grenouille.html'
if not old.exists():
    shutil.copy(D / 'clovis.html', old)
css = re.search(r'<style>(.*?)</style>', (H / 'clovis.tpl.html').read_text(encoding='utf-8'), re.S).group(1)
css = css[:css.index('.tilt,.pup,')].replace('summary{', 'summary{', 1)
word = re.search(r"function word\(\)\{return '(.*?)'\}", (H / 'clovis.tpl.html').read_text(encoding='utf-8'), re.S).group(1)
body = (H / 'm3.body.html').read_text(encoding='utf-8').replace('@@WORD@@', word).replace('@@JUGE@@', (H / 'm3.juge.html').read_text(encoding='utf-8') if (H / 'm3.juge.html').exists() else '')
js = (H / 'm3.js').read_text(encoding='utf-8')
head = '''<meta name="claude:viewport-fit-sides" content="cover">
<title>Identité de Clovis</title>
<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Bricolage+Grotesque:opsz,wght@12..96,400;12..96,600;12..96,750&display=swap">
<style>'''
(D / 'clovis.html').write_text(head + css + (H / 'm3.css').read_text(encoding='utf-8') + '</style>\n' + body + '\n<script>\n' + js + '\n</script>\n', encoding='utf-8', newline='\n')
print('ok')
