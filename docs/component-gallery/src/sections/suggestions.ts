import type { Translate } from "@/gallery";
export const suggestions = (t: Translate) => [
  t("Đợi kết nối STOMP trước khi tải lại bảng", "Wait for STOMP before refreshing the board"),
  t(
    "Bỏ đăng ký cũ để tránh nhận sự kiện hai lần",
    "Unsubscribe the old listener to prevent duplicate events",
  ),
  t("Kiểm thử mất kết nối trong khi di chuyển thẻ", "Test disconnection while moving a card"),
];
