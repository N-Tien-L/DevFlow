import unittest
from artifacts import verify


class BoundaryTests(unittest.TestCase):
    def test_rejects_foreign_and_missing_implementation(self):
        for jars in [[], ['auth-impl-1.jar', 'board-impl-1.jar']]:
            with self.assertRaises(ValueError):
                verify('service-auth', jars)

    def test_gateway_rejects_business_and_drivers(self):
        for jar in ('common-1.jar', 'auth-api-1.jar', 'ai-impl-1.jar', 'postgresql-42.jar'):
            with self.assertRaises(ValueError):
                verify('gateway', [jar])

    def test_rejects_hidden_database_dependencies(self):
        for jar in ('HikariCP-5.jar', 'r2dbc-postgresql-1.jar', 'hibernate-core-6.jar',
                    'spring-data-jpa-3.jar', 'jakarta.persistence-api-3.jar'):
            with self.subTest(jar=jar), self.assertRaises(ValueError):
                verify('gateway', [jar])
        with self.assertRaises(ValueError):
            verify('service-auth', ['auth-impl-1.jar', 'app-1.jar'])
        with self.assertRaises(ValueError):
            verify('gateway', [], ['BOOT-INF/classes/db/migration/V1__init.sql'])
