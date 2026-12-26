import base64
import hashlib
import shutil
import subprocess
import unittest

import matrix_view as mv


def page_data():
    entries = {}
    for k in mv.mc.ARMS:
        item = {"overall": dict.fromkeys(mv.SUMMARY, 1)}
        for s in mv.stages():
            if k != "A′" or s != "early.256":
                item[s] = dict.fromkeys(mv.DETAIL, 0 if k == "B" else 1)
                item[s]["pace"] = [620, 5] if k == "A" else [5, 620]
        item["barriers"] = [dict.fromkeys(mv.BARRIER, 2) for _ in mv.RELEASES]
        entries[k] = item
    return entries


def check_views(data):
    """Exercise only our own compiled-in template with numeric, local fixture data."""
    page = mv.html(data)
    program = page.split("<script>")[1].split("</script>")[0]
    before = """
const assert=require("node:assert/strict"), es={};
function Option(label,value){this.value=value;this.label=label}
const document={getElementById(id){
  if(!es[id])es[id]={value:"",options:[],add(o){this.options.push(o)},addEventListener(n,f){this.cb=f}};
  return es[id];
}};
"""
    after = """
assert.equal(es.a.value,"B");assert.equal(es.b.value,"C");
for(const x of ["a","b","field","load"])assert.equal(es[x].cb,render);
assert.equal(es.a.options.length,6);assert.equal(es.load.options.length,8);
let cases=0;
for(const a of Object.keys(arms))for(const b of Object.keys(arms)){
  es.a.value=a;es.b.value=b;
  for(const x of Object.keys(loads))for(const f of Object.keys(fields)){
    es.load.value=x;es.field.value=f;render();++cases;
    for(const id of ["numbers","chart","assets","release"]){
      const s=es[id].innerHTML;
      assert.ok(s.length>20);
      assert.doesNotMatch(s,/NaN|undefined|Infinity|<script/);
    }
    const markup=es.chart.innerHTML;
    const count=groups(x).length;
    assert.equal(markup.split("<tr>").length,2+count);
    assert.equal(markup.split("width:").length,1+count*2);
    for(const match of markup.matchAll(/width:([0-9.]+)%/g))assert.ok(+match[1]<=100);
    if(x==="age"&&(a==="A′"||b==="A′"))assert.ok(markup.includes("—"));
    if(a===b&&x!=="age")assert.ok(markup.includes("0 / ")||markup.includes("0.000 / "));
  }
}
console.log(cases);
"""
    result = subprocess.run(["node", "-"], input=before + program + after, capture_output=True, timeout=30,
                            encoding="utf8")
    if result.returncode:
        raise ValueError("selection check failed " + result.stderr[-1000:])
    return int(result.stdout)


class TestOfflineMatrixView(unittest.TestCase):
    def test_inline_integrity(self):
        page = mv.html({"some": "</script>"})
        self.assertEqual(page.count("</script>"), 1)
        self.assertNotIn("@@", page)
        self.assertNotIn("src=", page)
        self.assertNotIn("fetch(", page)
        self.assertIn("default-src 'none'", page)
        code = page.split("<script>")[1].split("</script>")[0]
        checksum = base64.b64encode(hashlib.sha256(code.encode("utf8")).digest()).decode("ascii")
        self.assertIn("script-src 'sha256-" + checksum + "'", page)

    def test_numeric_fields(self):
        self.assertEqual(mv.numbers(dict(a="1", note="omitted"), ["a"]), dict(a=1))
        for v in ("nan", "Infinity", "foo", -1, 2**53):
            with self.assertRaises(ValueError):
                mv.numbers(dict(a=v), ["a"])

    @unittest.skipUnless(shutil.which("node"), "Node required for the optional control sweep")
    def test_controls(self):
        self.assertEqual(check_views(page_data()), 6*6*8*22)


if __name__ == "__main__":
    unittest.main()
