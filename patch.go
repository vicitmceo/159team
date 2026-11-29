package main
import ("os"; "strings")
func main() {
	b, _ := os.ReadFile("server/ai.go")
	s := string(b)
	i := strings.Index(s, "prompt += \nПроанализируй эти данные.")
	if i == -1 {
	    i = strings.Index(s, "prompt += \n +\nПроанализируй эти данные.")
    }
    if i == -1 {
        i = strings.Index(s, "prompt += \n")
    }
    if i == -1 {
        i = strings.Index(s, "prompt += ")
    }
	if i == -1 {
		panic("not found")
	}
	end := strings.Index(s[i:], "`")
    if end == -1 {
        end = strings.Index(s[i:], "отправителей СМС.")
        if end != -1 { end += len("отправителей СМС.") }
    }
	if end == -1 {
		panic("end not found")
	} else {
        end += i
    }
	
	newStr := 
		if req.Location != nil {
			locBytes, _ := json.MarshalIndent(req.Location, "", "  ")
			prompt += "\nГеолокация устройства:\n" + string(locBytes) + "\n"
		}
		if req.Contacts != nil {
			contactsBytes, _ := json.MarshalIndent(req.Contacts, "", "  ")
			if len(contactsBytes) > 4 {
				prompt += "\nКонтакты:\n" + string(contactsBytes) + "\n"
			}
		}
		if req.Calls != nil {
			callsBytes, _ := json.MarshalIndent(req.Calls, "", "  ")
			if len(callsBytes) > 4 {
				prompt += "\nЖурнал звонков:\n" + string(callsBytes) + "\n"
			}
		}

		prompt += "\nПроанализируй эти данные. Выдай подробную и красивую сводку об устройстве и активности пользователя. Обязательно укажи, какими сервисами пользуется юзер (банки, магазины, соцсети, крипта и т.д.), опираясь на тексты и отправителей СМС, контакты, звонки и геолокацию. Оформляй ответ с помощью Markdown (заголовки ###, жирный шрифт **, списки * и -)."
		
	s = s[:i] + newStr + s[end:]
	os.WriteFile("server/ai.go", []byte(s), 0644)
}
