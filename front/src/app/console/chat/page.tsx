import { redirect } from 'next/navigation';

/** Old chat room routes are retired: send visitors to the App Studio home. */
export default function ConsoleChatRedirectPage() {
  redirect('/console/apps');
}
