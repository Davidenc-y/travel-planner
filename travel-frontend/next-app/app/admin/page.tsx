import { redirect } from 'next/navigation';
/** CY-B6：/admin 裸路径落到默认管理页（原为 Next 默认英文 404）。 */
export default function AdminIndexPage() {
  redirect('/admin/users');
}
