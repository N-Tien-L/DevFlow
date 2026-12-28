"""Check actual Boot archives, including local jars outside Gradle project resolution."""
from pathlib import Path
from zipfile import ZipFile

owners = 'auth board gitci ai notification'.split()


def verify(module, jars, paths=()):
    jars = [jar.lower() for jar in jars]
    if any(jar.startswith(('app-', 'service-', 'gateway-')) for jar in jars):
        raise ValueError('Nested executable dependency')
    if module == 'gateway' and any(p.startswith('BOOT-INF/classes/db/migration/') for p in paths):
        raise ValueError('Gateway contains migrations')
    impl = [owner for owner in owners for jar in jars if jar.startswith(owner + '-impl-')]
    if module == 'gateway':
        forbidden = ('common-', 'app-', 'postgresql-', 'h2-', 'mysql-', 'mariadb-', 'flyway-',
                     'spring-jdbc-', 'sqlite-jdbc-', 'ojdbc', 'mssql-jdbc-', 'hikaricp-', 'hibernate-core-',
                     'r2dbc-', 'spring-r2dbc-', 'spring-data-r2dbc-', 'spring-data-jpa-',
                     'jakarta.persistence-', 'liquibase-', 'jooq-')
        domain = tuple(owner + suffix for owner in owners for suffix in ('-api-', '-impl-'))
        if any(jar.startswith(forbidden + domain) for jar in jars):
            raise ValueError('gateway contains domain or database libraries')
    elif impl != [module.removeprefix('service-')]:
        raise ValueError(f'{module}: invalid implementations {impl}')


if __name__ == '__main__':
    for module in ['gateway'] + ['service-' + owner for owner in owners]:
        with ZipFile(Path('backend', module, 'build/libs', 'boot.jar')) as archive:
            verify(module, [Path(p).name for p in archive.namelist() if p.startswith('BOOT-INF/lib/')],
                   archive.namelist())
