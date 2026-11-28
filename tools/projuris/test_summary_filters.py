import unittest
from summary_filters import extract_status, summary_tasks_on


class SummaryFilterTests(unittest.TestCase):
    def task(self, status, planned="11/11/2026 10:00", fatal=None):
        return dict(situacao=status, prevista=planned, fatal=fatal)

    def test_includes_every_nonexcluded_status(self):
        statuses = ["Pendente", "Em execução", "A confirmar", "Revisão", "Outro status", None]
        tasks = [self.task(status) for status in statuses]
        self.assertEqual(summary_tasks_on(tasks, "11/11/2026"), tasks)

    def test_excludes_both_completed_statuses_with_case_accents_and_spaces(self):
        for status in ["Concluída com sucesso", "Concluída sem sucesso", "  CONCLUIDA  COM SUCESSO  "]:
            self.assertEqual(summary_tasks_on([self.task(status)], "11/11/2026"), [])

    def test_preserves_either_date_and_does_not_duplicate(self):
        both = self.task("Em execução", fatal="11/11/2026")
        fatal = self.task("Revisão", planned="10/11/2026", fatal="11/11/2026 17:00")
        other = self.task("Pendente", planned="12/11/2026")
        self.assertEqual(summary_tasks_on([both, fatal, other], "11/11/2026"), [both, fatal])

    def test_extracts_completed_and_unfamiliar_labeled_status(self):
        self.assertEqual(extract_status(["Concluída sem sucesso", "Descrição"]), "Concluída sem sucesso")
        self.assertEqual(extract_status(["Situação", "Em análise", "Cliente"]), "Em análise")


if __name__ == "__main__":
    unittest.main()
