"""CSV reader / writer for the AIDE MicroPython sandbox."""
def reader(lines, delimiter=',', quotechar='"'):
    if len(delimiter) != 1 or len(quotechar) != 1 or delimiter == quotechar:
        raise ValueError('invalid CSV dialect')
    record = []
    field = []
    quoted = False
    for line in lines:
        i = 0
        while i < len(line):
            c = line[i]
            i += 1
            if quoted:
                if c == quotechar:
                    if i < len(line) and line[i] == quotechar:
                        field.append(c)
                        i += 1
                    else:
                        quoted = False
                else:
                    field.append(c)
            elif c == delimiter:
                record.append(''.join(field))
                field = []
            elif c == quotechar and not field:
                quoted = True
            elif c not in '\r\n':
                field.append(c)
        if not quoted:
            if record or line.rstrip('\r\n'):
                record.append(''.join(field))
            yield record
            record = []
            field = []
    if quoted:
        raise ValueError('unclosed CSV field')


def DictReader(lines, fieldnames=None, restkey=None, restval=None, **kw):
    rows = reader(lines, **kw)
    if fieldnames is None:
        fieldnames = next(rows, None)
    for row in rows:
        if not row:
            continue
        result = dict(zip(fieldnames, row))
        if len(row) > len(fieldnames):
            result[restkey] = row[len(fieldnames):]
        for name in fieldnames[len(row):]:
            result[name] = restval
        yield result


class writer:
    def __init__(self, file, delimiter=',', quotechar='"', lineterminator='\r\n'):
        self.file = file
        self.d = delimiter
        self.q = quotechar
        self.end = lineterminator

    def writerow(self, row):
        fields = []
        for value in row:
            s = '' if value is None else str(value)
            if self.d in s or self.q in s or '\n' in s or '\r' in s:
                s = self.q + s.replace(self.q, self.q * 2) + self.q
            fields.append(s)
        if fields == ['']:
            fields[0] = self.q * 2
        return self.file.write(self.d.join(fields) + self.end)

    def writerows(self, rows):
        for row in rows:
            self.writerow(row)
